import { useCallback, useEffect, useRef, useState } from 'react';
import {
  findScan,
  putPart,
  scanCalls,
  type Decided,
  type PaperScan,
  type WhyRefused,
} from '../../api/paperForms';
import { useRepeatedly } from '../../shared/useRepeatedly';

/** In seconds, while somebody waits for the check, and otherwise. */
const SOON = 5;
const LATER = 30;
/** The store or the server took something so often without it getting there. */
const TRIES = 3;

export type NotSent =
  | { why: WhyRefused | 'HEIC' }
  | { why: 'LIMIT'; nextAt: string }
  /** Trying again can help. */
  | { why: 'FAILED' | 'NOT_REMOVED' }
  | { why: 'uploads-off' | 'not-found' | 'practice-suspended' };

/** What this page sends. Its name is nowhere else, and gone with the page. */
interface Sending {
  name: string;
  /** In percent. */
  done: number;
}

/** Ends the work on one file, for a reason that the page says. */
class Ended extends Error {
  readonly reason: NotSent;

  constructor(reason: NotSent) {
    super(reason.why);
    this.reason = reason;
  }
}

/** The page is loaded again, or asks who is signed in. Either says more than a message here. */
class Elsewhere extends Error {
  readonly to: 'reload' | 'session';

  constructor(to: Elsewhere['to']) {
    super(to);
    this.to = to;
  }
}

const pause = (time: number, signal: AbortSignal) =>
  new Promise<void>((resolve) => {
    const end = () => {
      clearTimeout(timer);
      signal.removeEventListener('abort', end);
      resolve();
    };
    const timer = setTimeout(end, time);
    signal.addEventListener('abort', end);
  });

async function sumOf(part: Blob): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', await part.arrayBuffer()));
}

const hex = (sum: Uint8Array) =>
  Array.from(sum, (byte) => byte.toString(16).padStart(2, '0')).join('');

/** The end of a name, in small letters. As FileKind in the server. */
const endingOf = (name: string) => {
  const dot = name.lastIndexOf('.');
  return dot < 1 ? '' : name.slice(dot + 1).toLowerCase();
};

/** What nobody has to ask the server about. */
function refusedHere(file: File, { limits }: PaperScan): NotSent | undefined {
  const ending = endingOf(file.name);
  if (ending === 'heic' || ending === 'heif') {
    return { why: 'HEIC' };
  }
  if (!limits.endings.includes(ending)) {
    return { why: 'KIND' };
  }
  if (file.size === 0) {
    return { why: 'EMPTY' };
  }
  return file.size > limits.size ? { why: 'TOO_LARGE' } : undefined;
}

/** What the server said no to, and isn't about one part. */
function stop(answer: Exclude<Decided<unknown>, { is: 'yes' }>): never {
  switch (answer.is) {
    case 'refused':
      if (answer.by.result === 'session-changed') {
        throw new Elsewhere('session');
      }
      throw new Ended({ why: answer.by.result === 'limit' ? 'FAILED' : answer.by.result });
    case 'file-refused':
      throw new Ended({ why: answer.why ?? 'KIND' });
    case 'upload-limit':
      throw new Ended(
        answer.nextAt === undefined ? { why: 'FAILED' } : { why: 'LIMIT', nextAt: answer.nextAt },
      );
    case 'files-closed':
      throw new Elsewhere('reload');
    case 'uploads-off':
      throw new Ended({ why: 'uploads-off' });
    default:
      throw new Ended({ why: 'FAILED' });
  }
}

/** Asks again when there was no answer. */
async function patiently<T>(
  work: () => Promise<Decided<T>>,
  signal: AbortSignal,
): Promise<Decided<T>> {
  for (let tries = 1; ; tries++) {
    try {
      const answer = await work();
      signal.throwIfAborted();
      return answer;
    } catch {
      signal.throwIfAborted();
      if (tries >= TRIES) {
        throw new Ended({ why: 'FAILED' });
      }
      await pause(1000 * tries, signal);
    }
  }
}

/**
 * The scan of one form on paper, which goes from here straight to the store. Nothing of it is kept
 * in the browser, so whoever comes back chooses the same file again, and only the rest is sent.
 */
export function usePaperScan(
  practice: string,
  request: string,
  email: string,
  /** It waits for no signature any more. */
  onClosed: () => void,
  onSessionChanged: () => void,
) {
  const [scan, setScan] = useState<PaperScan>();
  const [sending, setSending] = useState<Sending>();
  const [notSent, setNotSent] = useState<NotSent>();
  const [isRemoving, setRemoving] = useState(false);
  const own = useRef<AbortController>(undefined);
  useEffect(
    () => () => {
      own.current?.abort();
    },
    [],
  );

  const ask = useCallback(
    (signal: AbortSignal) => findScan(practice, request, email, signal),
    [practice, request, email],
  );
  const onAnswer = useCallback(
    (answer: Awaited<ReturnType<typeof findScan>>) => {
      if (answer.result === 'session-changed') {
        onSessionChanged();
      } else if (answer.result === 'done') {
        setScan(answer.shown);
        return answer.shown.file?.state === 'CHECKING' ? SOON : LATER;
      }
      return LATER;
    },
    [onSessionChanged],
  );
  const { hasFailed, askNow } = useRepeatedly({ ask, onAnswer, startAfter: 0 });

  async function send(file: File, known: PaperScan, signal: AbortSignal) {
    const calls = scanCalls(practice, request, email);
    const show = (done: number) => {
      setSending({ name: file.name, done });
    };
    const partOf = (number: number, size: number) => file.slice((number - 1) * size, number * size);

    /** What is there of the same file already, or nothing when it is another one. */
    async function goOn() {
      const before = known.file;
      if (
        before?.state !== 'UPLOADING' ||
        before.size !== file.size ||
        before.modified !== file.lastModified
      ) {
        return undefined;
      }
      const sums: { number: number; checksum: string }[] = [];
      for (const number of before.begun) {
        sums.push({ number, checksum: hex(await sumOf(partOf(number, before.partSize))) });
      }
      const answer = await patiently(() => calls.goOn(before.id, sums, signal), signal);
      if (answer.is === 'yes') {
        return { id: before.id, partSize: before.partSize, ...answer.data };
      }
      // Another one with the same size and date, or it is gone. Then it is sent as a new one.
      const isGone = answer.is === 'refused' && answer.by.result === 'not-found';
      return answer.is === 'file-changed' || answer.is === 'file-stuck' || isGone
        ? undefined
        : stop(answer);
    }

    async function add() {
      const press = crypto.randomUUID();
      const answer = await patiently(() => calls.add(press, file, signal), signal);
      return answer.is === 'yes'
        ? {
            id: answer.data.file,
            partSize: known.limits.partSize,
            arrived: [] as number[],
            whole: false,
          }
        : stop(answer);
    }

    async function sendPart(id: string, number: number, partSize: number) {
      const part = partOf(number, partSize);
      const sum = await sumOf(part);
      for (let tries = 1; ; tries++) {
        // A new address each time, because the one before can have got too old.
        const answer = await patiently(
          () => calls.addressOf(id, { number, checksum: hex(sum) }, signal),
          signal,
        );
        if (answer.is !== 'yes') {
          return stop(answer);
        }
        const checksum = btoa(String.fromCharCode(...sum));
        if (await putPart(answer.data.address, part, checksum, signal)) {
          return;
        }
        if (tries >= TRIES) {
          throw new Ended({ why: 'FAILED' });
        }
        await pause(1000 * tries, signal);
      }
    }

    show(0);
    const { id, partSize, arrived, whole } = (await goOn()) ?? (await add());
    if (whole) {
      return;
    }
    const count = Math.ceil(file.size / partSize);
    let missing = Array.from({ length: count }, (_, i) => i + 1).filter(
      (number) => !arrived.includes(number),
    );
    for (let rounds = 1; ; rounds++) {
      for (const [place, number] of missing.entries()) {
        show(Math.round(((count - missing.length + place) / count) * 100));
        await sendPart(id, number, partSize);
      }
      show(100);
      const answer = await patiently(() => calls.finish(id, signal), signal);
      if (answer.is === 'yes') {
        return;
      }
      if (answer.is !== 'parts-missing' || rounds >= TRIES) {
        return stop(answer);
      }
      missing = answer.parts ?? [];
    }
  }

  async function choose(file: File) {
    if (!scan || sending) {
      return;
    }
    setNotSent(undefined);
    const refused = refusedHere(file, scan);
    if (refused) {
      setNotSent(refused);
      return;
    }
    const stopped = new AbortController();
    own.current = stopped;
    try {
      await send(file, scan, stopped.signal);
    } catch (e) {
      if (stopped.signal.aborted) {
        return;
      }
      if (e instanceof Elsewhere) {
        (e.to === 'session' ? onSessionChanged : onClosed)();
      } else {
        // Also when the browser can't read it any more, because it was changed meanwhile.
        setNotSent(e instanceof Ended ? e.reason : { why: 'FAILED' });
      }
    }
    setSending(undefined);
    askNow();
  }

  async function remove(file: string) {
    setRemoving(true);
    setNotSent(undefined);
    const answer = await scanCalls(practice, request, email)
      .remove(file)
      .catch(() => undefined);
    setRemoving(false);
    if (answer?.is === 'files-closed') {
      onClosed();
    } else if (answer?.is === 'refused' && answer.by.result === 'session-changed') {
      onSessionChanged();
    } else if (answer?.is !== 'yes') {
      setNotSent({ why: 'NOT_REMOVED' });
    }
    askNow();
  }

  return {
    scan,
    /** Nothing is known yet, and the server doesn't answer. */
    isUnknown: hasFailed && scan === undefined,
    sending,
    notSent,
    isRemoving,
    askNow,
    choose: (file: File) => void choose(file),
    remove: (file: string) => void remove(file),
  };
}
