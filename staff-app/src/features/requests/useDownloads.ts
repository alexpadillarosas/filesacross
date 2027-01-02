import { useCallback, useEffect, useRef, useState } from 'react';
import { askForFile, NoAnswer, type FileDownload } from '../../api/recordDownloads';
import type { OpenResult } from '../../api/requests';

/** After so many failures in a row, the next ones would fail too, and each can take half a minute. */
const MOST_FAILURES = 3;

/** When nothing needs its frame any more: its address ended long ago. In milliseconds. */
const FRAME_KEPT = 120_000;

type Refused = Exclude<
  OpenResult<FileDownload>,
  { result: 'done' | 'session-changed' | 'not-found' | 'limit' }
>;

/**
 * Of one file. "started" says only that the browser was told to get it. Nobody here knows whether all
 * of it arrived, so nothing says so.
 */
export type FileState =
  | { is: 'waiting' | 'asking' | 'started' }
  | {
      is: 'failed';
      why: Refused['result'] | 'failed' | 'no-answer' | 'not-saved' | 'not-found';
    }
  | { is: 'limit'; nextAt: string };

/** One press. */
interface Press {
  files: readonly string[];
  isAll: boolean;
}

/** How one ended, and what that means for those after it. */
type End =
  | { next: 'goes-on' | 'nobody' }
  | { next: 'failed' }
  /** The others would be refused for the same reason. */
  | { next: 'same'; state: FileState };

interface DownloadsProps {
  practice: string;
  request: string;
  /** Of whoever is signed in. */
  email: string;
  onStarted: (file: string, firstDownloadedAt: string) => void;
  /** Each time that a press is over. What the page shows is old then. */
  onDone: () => void;
  onSessionChanged: () => void;
}

/**
 * The browser gets it from the store itself, and saves it. Nothing of it comes through this page. Each
 * has a frame of its own that nobody sees, so an error of the store never takes the place of this page,
 * and one never ends another.
 *
 * @param onPage when the store gave a page, and so no file. Not every browser says so when there was
 *   no answer at all
 */
function startSaving(address: string, onPage: () => void): void {
  const frame = document.createElement('iframe');
  frame.hidden = true;
  frame.referrerPolicy = 'no-referrer';
  frame.addEventListener('load', () => {
    frame.remove();
    onPage();
  });
  frame.src = address;
  document.body.append(frame);
  // A file that still comes goes on without it.
  setTimeout(() => {
    frame.remove();
  }, FRAME_KEPT);
}

/**
 * Downloads one file after the other, whoever pressed what. Each is asked for only when it is its
 * turn, because its address works only for about a minute. Leaving the page ends it, and hiding the
 * names doesn't.
 */
export function useDownloads(props: DownloadsProps) {
  const [states, setStates] = useState<ReadonlyMap<string, FileState & { byAll: boolean }>>(
    () => new Map(),
  );
  /**
   * Whose last download didn't start, or the browser said that it couldn't save it. An earlier one can
   * have worked, but nobody here knows which of them somebody opened.
   */
  const [notHere, setNotHere] = useState<ReadonlySet<string>>(() => new Set());
  const [isAllRunning, setAllRunning] = useState(false);
  /** The files of the last "all", once it is over. */
  const [all, setAll] = useState<{ files: readonly string[]; isStoreDown: boolean }>();
  const presses = useRef<Press[]>([]);
  const isRunning = useRef(false);
  const isStopped = useRef(false);
  const isGone = useRef(false);
  /** The last address of each file, so that news of an earlier one changes nothing. */
  const addresses = useRef(new Map<string, string>());
  const now = useRef(props);
  useEffect(() => {
    now.current = props;
  });
  useEffect(() => {
    isGone.current = false;
    return () => {
      isGone.current = true;
    };
  }, []);

  const set = useCallback(
    (files: readonly string[], state: FileState | undefined, byAll: boolean) => {
      setStates((before) => {
        const after = new Map(before);
        for (const file of files) {
          if (state) {
            after.set(file, { ...state, byAll });
          } else {
            after.delete(file);
          }
        }
        return after;
      });
      if (state?.is === 'started' || state?.is === 'failed' || state?.is === 'limit') {
        setNotHere((before) => {
          const after = new Set(before);
          for (const file of files) {
            if (state.is === 'started') {
              after.delete(file);
            } else {
              after.add(file);
            }
          }
          return after;
        });
      }
    },
    [],
  );

  async function getOne(file: string, isAll: boolean): Promise<End> {
    set([file], { is: 'asking' }, isAll);
    const { practice, request, email } = now.current;
    const answer = await askForFile(practice, request, file, email).catch(
      (error: unknown) => ({ result: error instanceof NoAnswer ? 'no-answer' : 'failed' }) as const,
    );
    if (isGone.current) {
      return { next: 'nobody' };
    }
    switch (answer.result) {
      case 'done': {
        const { address, firstDownloadedAt } = answer.shown;
        addresses.current.set(file, address);
        startSaving(address, () => {
          if (addresses.current.get(file) === address) {
            set([file], { is: 'failed', why: 'not-saved' }, isAll);
          }
        });
        set([file], { is: 'started' }, isAll);
        now.current.onStarted(file, firstDownloadedAt);
        return { next: 'goes-on' };
      }
      case 'session-changed':
        set([file], undefined, isAll);
        now.current.onSessionChanged();
        return { next: 'nobody' };
      case 'limit': {
        const state = { is: 'limit', nextAt: answer.nextAt } as const;
        set([file], state, isAll);
        return { next: 'same', state };
      }
      default: {
        const state = { is: 'failed', why: answer.result } as const;
        set([file], state, isAll);
        return answer.result === 'practice-suspended'
          ? { next: 'same', state }
          : { next: answer.result === 'not-found' ? 'goes-on' : 'failed' };
      }
    }
  }

  async function runPress({ files, isAll }: Press): Promise<End> {
    let failures = 0;
    let end: End = { next: 'goes-on' };
    for (const [place, file] of files.entries()) {
      if (isAll && isStopped.current) {
        set(files.slice(place), undefined, isAll);
        break;
      }
      end = await getOne(file, isAll);
      failures = end.next === 'failed' ? failures + 1 : 0;
      if (end.next === 'nobody' || end.next === 'same' || failures === MOST_FAILURES) {
        set(files.slice(place + 1), end.next === 'same' ? end.state : undefined, isAll);
        break;
      }
    }
    if (isAll && !isGone.current) {
      setAllRunning(false);
      setAll({ files, isStoreDown: failures === MOST_FAILURES });
    }
    return end;
  }

  async function run() {
    isRunning.current = true;
    for (let press = presses.current.shift(); press; press = presses.current.shift()) {
      const end = await runPress(press);
      if (isGone.current) {
        return;
      }
      if (end.next === 'nobody' || end.next === 'same') {
        for (const { files, isAll } of presses.current.splice(0)) {
          set(files, end.next === 'same' ? end.state : undefined, isAll);
          if (isAll) {
            setAllRunning(false);
          }
        }
      }
    }
    isRunning.current = false;
    now.current.onDone();
  }

  function press(files: readonly string[], isAll: boolean) {
    // What was said about a file that isn't here any more is old from now on.
    setStates(
      (before) =>
        new Map([...before].filter(([, it]) => it.is !== 'failed' || it.why !== 'not-found')),
    );
    set(files, { is: 'waiting' }, isAll);
    setAll(undefined);
    presses.current.push({ files, isAll });
    if (!isRunning.current) {
      void run();
    }
  }

  const started = all?.files.filter((file) => states.get(file)?.is === 'started').length ?? 0;
  return {
    stateOf: (file: string) => states.get(file),
    /** Whether it must be downloaded again, or for the first time, as far as this page knows. */
    isMissing: (file: string) => {
      const is = states.get(file)?.is;
      return is === 'waiting' || is === 'asking' || notHere.has(file);
    },
    /** Whether one wasn't there any more, and isn't among these. */
    isGone: (shown: readonly string[]) =>
      [...states].some(
        ([file, state]) =>
          state.is === 'failed' && state.why === 'not-found' && !shown.includes(file),
      ),
    isAllRunning,
    /** What "all" did, once it is over. Missing are also those that nobody asked for any more. */
    allDone: all && {
      started,
      missing: all.files.length - started,
      isStoreDown: all.isStoreDown,
    },
    download: (file: string) => {
      press([file], false);
    },
    downloadAll: (files: readonly string[]) => {
      isStopped.current = false;
      setAllRunning(true);
      press(files, true);
    },
    stop: () => {
      isStopped.current = true;
    },
  };
}

export type Downloads = ReturnType<typeof useDownloads>;

export const isPending = (state: FileState | undefined) =>
  state?.is === 'waiting' || state?.is === 'asking';
