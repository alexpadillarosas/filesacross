import { TooManyCalls } from '../../../api/calls';
import {
  addFile,
  addressOf,
  askAgainAbout,
  cancelSending,
  confirmFile,
  continueFile,
  finishFile,
  leaveOutFile,
  NoDecision,
  putPart,
  removeFile,
  seeFiles,
  sendRecords,
  takeBackFiles,
  type Compared,
  type Decided,
  type DeliveryKind,
  type No,
  type PartSum,
  type RefusedFile,
  type RefusedWhy,
  type UploadedFile,
  type UploadedFiles,
  type Why,
} from '../../../api/uploads';

type JobState =
  /** It is in the queue, or on its way. */
  | 'sending'
  | 'arrived'
  /** It was begun, and this page hasn't got it. */
  | 'unfinished'
  /** Trying again can help. */
  | 'failed'
  /** Trying again doesn't. */
  | 'stuck'
  /** It isn't the same any more as when it was chosen, or as what arrived before. */
  | 'changed'
  | 'removing';

/**
 * One that has arrived is being checked, waits until somebody says whose it is, is the right one
 * because somebody said so, or has passed.
 */
export type FileState =
  Exclude<JobState, 'arrived'> | 'checking' | 'question' | 'confirmed' | 'passed';

export const isArrived = ({ state }: { state: FileState }) =>
  state === 'checking' || state === 'question' || state === 'confirmed' || state === 'passed';

const CHECKED = {
  UPLOADING: 'checking',
  CHECKING: 'checking',
  QUESTION: 'question',
  CONFIRMED: 'confirmed',
  PASSED: 'passed',
} as const;

export interface ShownFile {
  /** The same for as long as the page shows it, also when it is refused. */
  key: string;
  /** Of the server, once it knows the file. */
  id?: string | undefined;
  name: string;
  size: number;
  /** In bytes. */
  sent: number;
  state: FileState;
  /** Once its check has ended. */
  compared?: Compared | undefined;
  /** Whether its check takes longer than usual. */
  isLate: boolean;
  /** For a new tab, while it is asked whose the file is and this page has it. */
  address?: string | undefined;
  /** Whether somebody opened it from this page, or said so. */
  isOpened?: boolean;
}

export interface ShownRefusal extends RefusedFile {
  key: string;
}

/** What a check that ended while the page was open says. */
export interface CheckNews {
  id: string;
  name: string | undefined;
  /** Left out when it was accepted. */
  why?: RefusedWhy;
  /** Left out when it wasn't accepted. */
  compared?: Compared | undefined;
  inner?: string | undefined;
}

/** Something that was chosen and isn't sent, or that couldn't be done with a file. */
export interface NotAdded {
  name: string;
  why:
    | Why
    | 'FOLDER'
    | 'HEIC'
    | 'TWICE'
    | 'GONE'
    | 'LIMIT'
    | 'NOT_REMOVED'
    /** The server said no. */
    | 'KEPT'
    /** Without the last one, nothing would be sent. */
    | 'KEPT_LAST'
    | 'NOT_LEFT_OUT'
    | 'LAST'
    | 'TIME_OVER';
  nextAt?: string | undefined;
  /** Of the file, when the server knew it. */
  id?: string | undefined;
}

export type SendProblem =
  | 'no-files'
  | 'refused'
  /** Somebody must say whose a file is. */
  | 'waiting'
  | 'unfinished'
  | 'name-missing'
  | 'name-too-long'
  | 'kind-missing'
  | 'files-changed'
  | 'not-sent'
  | 'too-busy'
  /** These records were sent too often within a day. */
  | 'send-limit'
  /** They were sent, and then somebody else took them back. */
  | 'taken-back'
  | 'cancelled';

/** What became of an answer about refused files that were sent, when it isn't what was wanted. */
export type AnswerProblem =
  /** Nobody knows whether it arrived. */
  | 'lost'
  | 'too-busy'
  | 'last-file'
  /** The server didn't take it. */
  | 'changed'
  /** Somebody else was faster. */
  | 'answered';

/** Why an answer about whose a file is didn't count, or whether nobody knows that. */
export type ConfirmProblem =
  | 'lost'
  | 'too-busy'
  | 'changed'
  /** Somebody else gave the other answer before. */
  | 'answered'
  | 'name-missing'
  | 'name-too-long';

export interface UploadView {
  /** What the server said last. */
  known: UploadedFiles | 'loading' | 'failed' | 'too-busy' | 'off';
  files: ShownFile[];
  /** Those that weren't accepted, also the ones that were left out. */
  refused: ShownRefusal[];
  /** The results that came last. */
  news: CheckNews[];
  /** How many times somebody left a file out on this page. */
  leftOut: number;
  /** What became of what was chosen last. It is a new list each time, also with the same content. */
  notAdded: NotAdded[];
  /** Chosen here, and unknown to the server when somebody else sent the records. */
  notSent: string[];
  /** Whether something is on its way, and can't go on by itself at the moment. */
  waiting: boolean;
  name: string;
  kind: DeliveryKind | undefined;
  sending: boolean;
  /** By somebody on this page. */
  justSent: boolean;
  /**
   * Whether the practice got something while the page was open, and a file is missing in it. Until
   * somebody here wants to add that.
   */
  hasArrived: boolean;
  /** Whether what was sent stopped being sent while this page showed it. */
  cameBack: boolean;
  /** How many times somebody on this page took back what was sent. */
  tookBack: number;
  /** While the answer about refused files that were sent is on its way. */
  answering: boolean;
  answerProblem: AnswerProblem | undefined;
  /** The key of the file while an answer about whose it is is on its way. */
  confirming: string | undefined;
  /** It is a new one each time. */
  confirmProblem: { is: ConfirmProblem } | undefined;
  /** The key of a file that was sent, while it is being taken out. */
  removing: string | undefined;
  /** The key of the file that somebody here opened or answered about last. It is a new one each time. */
  turnedTo: { key: string } | undefined;
  /** Why pressing didn't send anything. It is a new list each time. */
  problems: SendProblem[];
  /** From when on it can be sent again, after "send-limit". */
  sendAt: string | undefined;
}

/** One file that this page has. */
interface Job {
  key: string;
  file: File;
  /** Unknown until the server knows it. */
  id?: string;
  /** Of the server, and perhaps the same file. They are compared before anything of it is sent. */
  before?: UploadedFile;
  /** Whether something of it was there before this page had it. */
  isContinued: boolean;
  partSize: number;
  /** The parts that needn't be sent any more, and how much of the others is on its way. */
  arrived: Set<number>;
  onTheWay: Map<number, number>;
  state: JobState;
  stop: AbortController;
  /** Whether the server can know it, although it never said so. */
  isAsked: boolean;
  /** The refused file that it takes the place of. */
  replaces?: string | undefined;
}

/** So many files at once, so that one computer leaves something for everybody else. */
const FILES = 2;
/** And so many parts, of all of them together. Each is in memory for a moment. */
const PARTS = 3;
/** The store took a part so often without it getting there. */
const TRIES = 3;
/** While something is on its way, somebody else can add or remove a file. */
const PAUSE = 5000;
const LONGEST_PAUSE = 30_000;
/** Each question about a check that goes on comes so many times later than the one before. */
const SLOWER = 1.5;
/** Without a break. A place where uploads are repaired can take that long, and nobody waits longer. */
const LONGEST_AWAY = 10 * 60_000;

/** Ends the work on one file. */
class Ended extends Error {
  readonly why: No | 'failed' | 'unreadable';

  constructor(why: Ended['why']) {
    super(why);
    this.why = why;
  }
}

const hex = (sum: Uint8Array) =>
  Array.from(sum, (byte) => byte.toString(16).padStart(2, '0')).join('');

/** The end of a name, in small letters. As FileKind in the server. */
const endingOf = (name: string) => {
  const dot = name.lastIndexOf('.');
  return dot < 1 ? '' : name.slice(dot + 1).toLowerCase();
};

/**
 * What a browser shows in a tab and never runs as a page. An address of ours that was made here
 * belongs to this site, so the type comes from the ending, and never from the file itself.
 */
const SHOWABLE: Partial<Record<string, string>> = {
  pdf: 'application/pdf',
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
};

/** What nobody can see in a name. This and the next one are as TypedName in the server. */
const UNSEEN =
  /\p{Cf}|\u034f|\u17b4|\u17b5|[\u115f\u1160\u2065\u2800\u3164\uffa0]|[\u180b-\u180f]|[\ufe00-\ufe0f]|[\ufff0-\ufff8]|[\u{e0000}-\u{e0fff}]/gu;

/** A name as the server keeps it. */
const cleaned = (name: string) =>
  name
    .replace(UNSEEN, '')
    .replace(/[\p{Z}\p{C}]+/gu, ' ')
    .trim();

/** What is left of a name whatever the server does to it. Different names can have the same. */
const lettersOf = (name: string) =>
  name
    .replace(UNSEEN, '')
    .normalize('NFKD')
    .replace(/[^\p{L}\p{N}]/gu, '');

/** Lets only some do something at the same time. */
function places(most: number) {
  let free = most;
  const queue: (() => void)[] = [];
  return async <T>(work: () => Promise<T>): Promise<T> => {
    if (free > 0) {
      free--;
    } else {
      await new Promise<void>((next) => queue.push(next));
    }
    try {
      return await work();
    } finally {
      const next = queue.shift();
      if (next) {
        next();
      } else {
        free++;
      }
    }
  };
}

/** Until the time is over, the connection is back, or nobody wants it any more. */
const pause = (time: number, signal: AbortSignal) =>
  new Promise<void>((resolve) => {
    const end = () => {
      clearTimeout(timer);
      window.removeEventListener('online', end);
      signal.removeEventListener('abort', end);
      resolve();
    };
    const timer = setTimeout(end, time);
    window.addEventListener('online', end);
    signal.addEventListener('abort', end);
  });

interface Hooks {
  /** A part has arrived, so somebody is still there. */
  onProgress: () => void;
  /** The link isn't open in this browser any more. */
  onClosed: () => void;
  /** The files were sent, by this page or by somebody else. */
  onSent: () => void;
  /**
   * They aren't sent any more, or the time of the Request is over. So what can be answered in
   * another way is different now, too.
   */
  onReturned: () => void;
  /** The link is only for adding missing files now, so many. It says so with each list. */
  onAdding: (missing: number) => void;
}

/**
 * The files of one Request, in one window. They go from here straight to the store. The server only
 * says where each part goes, and everything is asked again after a lost answer. Nothing here is kept
 * in the browser, so whoever comes back chooses the same file again, and only the rest is sent.
 */
export function createUploads(link: string, hooks: Hooks, hasArrived = false) {
  let view: UploadView = {
    known: 'loading',
    files: [],
    refused: [],
    news: [],
    leftOut: 0,
    notAdded: [],
    notSent: [],
    waiting: false,
    name: '',
    kind: undefined,
    sending: false,
    justSent: false,
    hasArrived,
    cameBack: false,
    tookBack: 0,
    answering: false,
    answerProblem: undefined,
    confirming: undefined,
    confirmProblem: undefined,
    removing: undefined,
    turnedTo: undefined,
    problems: [],
    sendAt: undefined,
  };
  const listeners = new Set<() => void>();
  const all = new AbortController();
  const isOver = () => all.signal.aborted;
  const jobs: Job[] = [];
  /** What the server may still name for a moment. */
  const removed = new Set<string>();
  /** Those that began here. */
  const own = new Set<string>();
  /** By ID, what the page called a file before it was refused. So it stays in its place there. */
  const keys = new Map<string, string>();
  /** By ID: those that somebody must perhaps look at, also after they were sent. */
  const local = new Map<string, File>();
  /** By ID, for a new tab. Each keeps its file in memory until it is given back. */
  const addresses = new Map<string, string>();
  /** By ID. Only this page knows it, and it claims nothing. */
  const opened = new Set<string>();
  const inOrder = places(1);
  const inFiles = places(FILES);
  const inParts = places(PARTS);
  /** The same until they are sent, so that they are sent once, however often somebody presses. */
  let press = crypto.randomUUID();
  let waiting = 0;
  /** How often this page changed something. An older list doesn't know it. */
  let changes = 0;
  /** How often it asked for the list. Only the last answer counts. */
  let looks = 0;
  let next: ReturnType<typeof setTimeout> | undefined;
  /** Until it asks again how the checks are going. */
  let slowly = PAUSE;
  /**
   * What somebody here chose about refused files that were sent, until a list says what became of
   * it: to go on without these ones, or to replace them. Or to cancel what was sent then.
   */
  let wish: { without: string[] } | { cancel: string } | 'replace' | undefined;
  /** Whether what was sent goes on although somebody here wanted to stop it. */
  let isCancelFailed = false;
  /** The answer about whose a file is that is on its way, and whether it counted. */
  let answerOnItsWay: { id: string; counted: Promise<boolean> } | undefined;
  /** What an answer that had a problem was about. Each list can show that there is none any more. */
  let doubt: { key: string; id: string; isAgain: boolean; isShown: boolean } | undefined;

  function set(part: Partial<UploadView>) {
    if (isOver()) {
      return;
    }
    view = { ...view, ...part };
    view.files = shown();
    view.refused = refusals();
    listeners.forEach((listener) => {
      listener();
    });
  }
  /** Whoever left this Request may have another one open now, and that one goes on. */
  const close = () => {
    if (!isOver()) {
      hooks.onClosed();
    }
  };
  const refresh = () => {
    set({ waiting: waiting > 0 });
  };

  const sentOf = ({ file, partSize, arrived, onTheWay }: Job) => {
    let sum = 0;
    arrived.forEach((number) => {
      sum += Math.min(partSize, file.size - (number - 1) * partSize);
    });
    onTheWay.forEach((bytes) => (sum += bytes));
    return Math.min(sum, file.size);
  };

  function shown(): ShownFile[] {
    const known = typeof view.known === 'string' ? [] : view.known.files;
    if (typeof view.known !== 'string' && view.known.sent) {
      return known.map(({ id, name, size, state, compared, late }) => ({
        ...{ key: keys.get(id) ?? id, id, name, size, sent: size, compared, isLate: late },
        state: CHECKED[state],
        ...lookAt(id),
      }));
    }
    const ofServer = known
      .filter(({ id }) => !removed.has(id))
      .map(({ id, name, size, state, compared, late }): ShownFile => {
        const job = jobs.find((one) => one.id === id);
        const isWhole = state !== 'UPLOADING';
        return {
          key: job?.key ?? keys.get(id) ?? id,
          id,
          name,
          size,
          sent: isWhole ? size : job ? sentOf(job) : 0,
          compared,
          isLate: late,
          ...lookAt(id),
          state:
            job?.state === 'removing'
              ? 'removing'
              : isWhole || job?.state === 'arrived'
                ? CHECKED[state]
                : (job?.state ?? 'unfinished'),
        };
      });
    const own = jobs
      .filter(({ id }) => id === undefined || !known.some((one) => one.id === id))
      .map((job): ShownFile => {
        const { name, size } = job.file;
        const state = job.state === 'arrived' ? 'checking' : job.state;
        return { key: job.key, id: job.id, name, size, sent: sentOf(job), state, isLate: false };
      });
    return [...ofServer, ...own];
  }

  const lookAt = (id: string) => ({ address: addresses.get(id), isOpened: opened.has(id) });

  const refusals = (): ShownRefusal[] =>
    typeof view.known === 'string'
      ? []
      : view.known.refused.map((file) => ({ ...file, key: keys.get(file.id) ?? file.id }));

  /**
   * Asks until the server decides. While the connection or the store is away, the page says that it
   * waits. What only a person can help with ends, so that it keeps no place of the others.
   */
  async function patiently<T>(
    work: (signal: AbortSignal) => Promise<Decided<T>>,
    signal: AbortSignal,
  ): Promise<{ answer: Decided<T>; waited: boolean }> {
    let isWaiting = false;
    let unknown = 0;
    let awaySince: number | undefined;
    try {
      for (let tries = 0; ; tries++) {
        signal.throwIfAborted();
        try {
          const answer = await work(signal);
          return { answer, waited: isWaiting };
        } catch (e) {
          signal.throwIfAborted();
          const isAway = e instanceof NoDecision && e.isAway;
          awaySince = isAway ? (awaySince ?? Date.now()) : undefined;
          const isUnknown = e instanceof NoDecision && !isAway;
          if (isUnknown) {
            unknown++;
          }
          if (
            unknown >= TRIES ||
            (awaySince !== undefined && Date.now() - awaySince >= LONGEST_AWAY)
          ) {
            throw new Ended('failed');
          }
          if (!isUnknown && !isWaiting) {
            isWaiting = true;
            waiting++;
            refresh();
          }
          await pause(
            e instanceof TooManyCalls ? e.wait : Math.min(1000 * 2 ** tries, LONGEST_PAUSE),
            signal,
          );
        }
      }
    } finally {
      if (isWaiting) {
        waiting--;
        refresh();
      }
    }
  }

  /** The same, for what must be a yes. */
  async function yes<T>(work: (signal: AbortSignal) => Promise<Decided<T>>, signal: AbortSignal) {
    const { answer, waited } = await patiently(work, signal);
    if (answer.is !== 'yes') {
      throw new Ended(answer.is);
    }
    return { data: answer.data, waited };
  }

  const partOf = ({ file, partSize }: Job, number: number) =>
    file.slice((number - 1) * partSize, number * partSize);

  async function sumOf(part: Blob) {
    let bytes: ArrayBuffer;
    try {
      bytes = await part.arrayBuffer();
    } catch {
      // The browser reads a file only as it was when it was chosen.
      throw new Ended('unreadable');
    }
    return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
  }

  async function sendPart(job: Job, id: string, number: number, signal: AbortSignal) {
    const part = partOf(job, number);
    for (let tries = 1; ; tries++) {
      signal.throwIfAborted();
      const sum = await sumOf(part);
      // A new address each time, because the one before can have got too old.
      const { data, waited } = await yes(
        (now) => addressOf(link, id, { number, checksum: hex(sum) }, now),
        signal,
      );
      signal.throwIfAborted();
      const isSent = await putPart(
        data.address,
        part,
        btoa(String.fromCharCode(...sum)),
        (bytes) => {
          job.onTheWay.set(number, Math.min(bytes, part.size));
          refresh();
        },
        signal,
      );
      signal.throwIfAborted();
      job.onTheWay.delete(number);
      if (isSent) {
        job.arrived.add(number);
        refresh();
        hooks.onProgress();
        return;
      }
      refresh();
      if (waited) {
        // The connection was away, and that is no fault of the store.
        tries = 1;
      }
      if (tries >= TRIES) {
        throw new Ended('failed');
      }
      await pause(1000 * tries, signal);
    }
  }

  /** What is missing, a few parts at a time. The first one that can't be sent stops the others. */
  async function sendParts(job: Job, id: string, numbers: number[]) {
    const stop = new AbortController();
    const signal = AbortSignal.any([job.stop.signal, stop.signal]);
    const problems: Ended[] = [];
    await Promise.all(
      numbers.map((number) =>
        inParts(() => sendPart(job, id, number, signal)).catch((e: unknown) => {
          problems.push(e instanceof Ended ? e : new Ended('failed'));
          stop.abort();
        }),
      ),
    );
    job.stop.signal.throwIfAborted();
    const [first] = problems;
    if (first) {
      throw first;
    }
  }

  function notAdd(job: Job, about: Omit<NotAdded, 'name'>) {
    drop(job);
    set({ notAdded: [...view.notAdded, { name: job.file.name, id: job.id, ...about }] });
  }

  /**
   * Tells the server of a new file.
   *
   * @returns whether it can be sent
   */
  async function register(job: Job) {
    const { signal } = job.stop;
    signal.throwIfAborted();
    if (job.id !== undefined) {
      return true;
    }
    job.isAsked = true;
    const { answer } = await patiently(
      (now) => addFile(link, job.key, job.file, job.replaces, now),
      signal,
    );
    signal.throwIfAborted();
    switch (answer.is) {
      case 'yes':
        job.id = answer.data.file;
        own.add(job.id);
        keys.set(job.id, job.key);
        changes++;
        refresh();
        return true;
      case 'file-refused':
        notAdd(job, { why: answer.why ?? 'KIND' });
        return false;
      case 'upload-limit':
        notAdd(job, { why: 'LIMIT', nextAt: answer.nextAt });
        return false;
      case 'files-closed':
        // The list says whether somebody sent the others, or the time of the Request is over.
        set({ notSent: [...view.notSent, job.file.name] });
        break;
      default:
    }
    throw new Ended(answer.is);
  }

  async function sendFile(job: Job, id: string) {
    const { signal } = job.stop;
    const count = Math.ceil(job.file.size / job.partSize);
    let missing = Array.from({ length: count }, (_, i) => i + 1).filter(
      (number) => !job.arrived.has(number),
    );
    for (let rounds = 1; ; rounds++) {
      await sendParts(job, id, missing);
      const { answer } = await patiently((now) => finishFile(link, id, now), signal);
      if (answer.is === 'yes') {
        job.state = 'arrived';
        changes++;
        refresh();
        return;
      }
      if (answer.is !== 'parts-missing' || rounds === TRIES) {
        throw new Ended(answer.is === 'parts-missing' ? 'failed' : answer.is);
      }
      missing = answer.parts ?? [];
      missing.forEach((number) => job.arrived.delete(number));
      refresh();
    }
  }

  /** What was there before stays as it is, and this one is sent beside it. */
  function startAsNew(job: Job, partSize: number) {
    delete job.id;
    delete job.before;
    job.isContinued = false;
    job.partSize = partSize;
    job.arrived.clear();
    job.onTheWay.clear();
    refresh();
  }

  /**
   * Whether what the server has of a file is of the one that was chosen again. Only what both know
   * can be compared here. The server compares the rest when it is sent.
   *
   * @returns whether anything is left to do
   */
  async function compare(job: Job, before: UploadedFile, partOfNew: number) {
    const { id } = before;
    const { signal } = job.stop;
    job.partSize = before.partSize;
    const sums: PartSum[] = [];
    for (const number of before.begun) {
      signal.throwIfAborted();
      sums.push({ number, checksum: hex(await sumOf(partOf(job, number))) });
    }
    const { answer } = await patiently(
      (now) => continueFile(link, id, sums, job.replaces, now),
      signal,
    );
    signal.throwIfAborted();
    const isSameName = before.name === cleaned(job.file.name);
    if (answer.is === 'yes' && answer.data.whole && isSameName) {
      changes++;
      if (own.has(id)) {
        delete job.before;
        job.state = 'arrived';
        refresh();
      } else {
        // Somebody finished it meanwhile, and nobody compared it with this one.
        notAdd(job, { why: 'TWICE' });
      }
      return false;
    }
    if (answer.is === 'yes' && !answer.data.whole) {
      delete job.before;
      job.arrived = new Set(answer.data.arrived);
      job.isContinued = !own.has(id);
      return true;
    }
    if (answer.is !== 'yes' && answer.is !== 'file-changed') {
      throw new Ended(answer.is);
    }
    let isTooLate = typeof view.known !== 'string' && view.known.timeOver;
    const isInItsPlace = answer.is !== 'yes' && before.name === job.file.name;
    if (isInItsPlace) {
      // What this page knows can be old, and after the time nothing could take its place.
      const { answer: list } = await patiently((now) => seeFiles(link, now), signal);
      signal.throwIfAborted();
      if (list.is !== 'yes') {
        throw new Ended(list.is);
      }
      if (list.data.sent || !list.data.open) {
        throw new Ended('files-closed');
      }
      isTooLate = list.data.timeOver;
    }
    if (isTooLate) {
      // So the one that is there waits for the right file.
      notAdd(job, { why: 'TIME_OVER' });
      return false;
    }
    if (isInItsPlace) {
      // Only its name, size and date are the same. The old one can never be finished with this.
      const { answer: end } = await patiently(() => removeFile(link, id), signal);
      if (end.is !== 'yes' && end.is !== 'not-found') {
        throw new Ended(end.is);
      }
      removed.add(id);
      changes++;
    }
    startAsNew(job, partOfNew);
    return true;
  }

  async function upload(job: Job, partOfNew: number) {
    job.stop.signal.throwIfAborted();
    if (job.before && !(await compare(job, job.before, partOfNew))) {
      return;
    }
    while (await register(job)) {
      const { id = '' } = job;
      try {
        await sendFile(job, id);
        return;
      } catch (e) {
        if (!job.isContinued || !(e instanceof Ended)) {
          throw e;
        }
        if (e.why === 'files-closed') {
          // A colleague was faster.
          notAdd(job, { why: 'TWICE' });
          return;
        }
        if (e.why !== 'file-changed') {
          throw e;
        }
        startAsNew(job, partOfNew);
      }
    }
  }

  function drop(job: Job) {
    const at = jobs.indexOf(job);
    if (at >= 0) {
      jobs.splice(at, 1);
    }
  }

  /**
   * First the server hears of all of them, in their order, and then they are sent. So nobody can
   * send the records without one that still waits here.
   */
  async function begin(these: Job[], partOfNew: number) {
    const fail = (job: Job, e: unknown) => {
      if (!job.stop.signal.aborted) {
        ended(job, e instanceof Ended ? e.why : 'failed');
      }
    };
    await Promise.all(
      these.map((job) =>
        inOrder(() => (job.before ? Promise.resolve(true) : register(job))).catch((e: unknown) => {
          fail(job, e);
        }),
      ),
    );
    these
      .filter((job) => job.state === 'sending' && jobs.includes(job))
      .forEach((job) => {
        void inFiles(() => upload(job, partOfNew))
          .catch((e: unknown) => {
            fail(job, e);
          })
          .then(look);
      });
    await look();
  }

  function ended(job: Job, why: Ended['why']) {
    job.onTheWay.clear();
    switch (why) {
      case 'not-signed-in':
        close();
        return;
      case 'not-found':
        notAdd(job, { why: 'GONE' });
        return;
      case 'files-closed':
      case 'uploads-off':
        // The list says what happened.
        drop(job);
        break;
      case 'file-changed':
      case 'unreadable':
        job.state = 'changed';
        break;
      case 'file-stuck':
        job.state = 'stuck';
        break;
      default:
        job.state = 'failed';
    }
    refresh();
  }

  const isRunning = () => jobs.some(({ state }) => state === 'sending');

  /** What the server has now. */
  async function look() {
    clearTimeout(next);
    if (isOver()) {
      return;
    }
    const before = changes;
    const mine = ++looks;
    const answer = await seeFiles(link, all.signal).catch((e: unknown) =>
      e instanceof TooManyCalls ? ('too-busy' as const) : ('failed' as const),
    );
    if (isOver() || mine !== looks) {
      return;
    }
    if (typeof answer === 'string') {
      if (typeof view.known === 'string') {
        set({ known: answer });
      }
    } else if (answer.is === 'not-signed-in') {
      close();
      return;
    } else if (answer.is !== 'yes') {
      stopJobs();
      set({ known: 'off' });
    } else if (before !== changes) {
      await look();
      return;
    } else {
      keep(answer.data);
    }
    later();
  }

  /**
   * While something is on its way, or while a check goes on or a question waits and somebody can
   * see the page.
   */
  function later() {
    clearTimeout(next);
    if (isRunning()) {
      next = setTimeout(() => void look(), PAUSE);
    } else if (isGoingOn() && document.visibilityState === 'visible') {
      next = setTimeout(() => void look(), slowly);
      slowly = Math.min(slowly * SLOWER, LONGEST_PAUSE);
    }
  }

  /** After "Send records", the time for an answer can end, and a colleague can give it. */
  const isGoingOn = () =>
    view.files.some(({ state }) => state === 'checking') ||
    (typeof view.known !== 'string' &&
      Boolean(view.known.sent) &&
      // Once the practice has it, the link goes on when a file is missing. Only the list says so.
      (view.known.adding !== undefined ||
        view.files.some(({ state }) => state === 'question') ||
        view.refused.length > 0));

  function onVisible() {
    if (document.visibilityState === 'visible' && isGoingOn()) {
      slowly = PAUSE;
      void look();
    } else {
      later();
    }
  }

  /** What ended since the list before, for those who hear the page. */
  function newsOf(known: UploadedFiles): CheckNews[] {
    if (typeof view.known === 'string') {
      return [];
    }
    const { files: before, refused } = view.known;
    return [
      ...known.files
        .filter(({ id, compared }) => compared && !removed.has(id))
        .filter(({ id }) => !before.find((one) => one.id === id)?.compared)
        .map(({ id, name, compared }) => ({ id, name, compared })),
      ...known.refused
        .filter(({ id }) => !refused.some((one) => one.id === id))
        .map(({ id, name, why, inner }) => ({ id, name, why, inner })),
    ];
  }

  const statesOf = (known: UploadView['known']) =>
    typeof known === 'string'
      ? known
      : [...known.files.map(({ id, state }) => id + state), ...known.refused.map(({ id }) => id)]
          .sort()
          .join();

  const isAskedIn = ({ sent, refused }: UploadedFiles) =>
    Boolean(sent) && refused.some(({ leftOut }) => !leftOut);

  /** What the list says about the wish, or nothing while it is still asked. */
  function becameOf(known: UploadedFiles): Partial<UploadView> | undefined {
    if (wish === undefined) {
      return undefined;
    }
    const isCancel = typeof wish !== 'string' && 'cancel' in wish;
    if (!known.sent) {
      // Otherwise the page itself says what happened.
      return (wish === 'replace' && known.returned === 'REPLACING') ||
        (isCancel && known.returned === 'CANCELLED')
        ? { tookBack: view.tookBack + 1 }
        : {};
    }
    if (typeof wish !== 'string' && 'cancel' in wish) {
      // Somebody else did it before, and sent them again.
      return known.sent.at === wish.cancel ? undefined : { answerProblem: 'changed' };
    }
    if (
      wish !== 'replace' &&
      // What was somebody else's is gone then. The others stay, so that the page can name them.
      wish.without.every((id) => known.refused.every((one) => one.id !== id || one.leftOut))
    ) {
      return { leftOut: view.leftOut + 1 };
    }
    return isAskedIn(known) ? undefined : { answerProblem: 'answered' };
  }

  /** What a list says about an answer that had a problem, once it shows how it stands. */
  function afterDoubt(known: UploadedFiles, hasChanged: boolean): Partial<UploadView> {
    const is = view.confirmProblem?.is;
    if (!doubt || is === undefined) {
      return {};
    }
    if (is === 'answered' || is === 'changed') {
      // The first list is the one that it speaks of.
      const isOld = doubt.isShown && hasChanged;
      doubt.isShown = true;
      return isOld ? { confirmProblem: undefined } : {};
    }
    const { id, key, isAgain } = doubt;
    const isAsked = known.files.some((one) => one.id === id && one.state === 'QUESTION');
    // It did arrive, and what was pressed is gone.
    return isAsked === isAgain ? { confirmProblem: undefined, turnedTo: { key } } : {};
  }

  function keep(known: UploadedFiles) {
    const wasSent = typeof view.known !== 'string' && view.known.sent;
    const news = newsOf(known);
    const hasChanged =
      statesOf(known) !== statesOf(view.known) || Boolean(known.sent) !== Boolean(wasSent);
    if (hasChanged) {
      slowly = PAUSE;
    }
    if (known.sent && !wasSent) {
      // By somebody else, because this page sends nothing before all of them have arrived.
      const names = jobs
        .filter(
          ({ id, state }) =>
            state !== 'removing' &&
            ![...known.files, ...known.refused].some((one) => one.id === id),
        )
        .map(({ file }) => file.name);
      set({ notSent: [...view.notSent, ...names] });
    }
    jobs.forEach(({ id, file, state }) => {
      if (id !== undefined && state === 'arrived') {
        local.set(id, file);
      }
    });
    if (known.sent || !known.open) {
      stopJobs();
    }
    keepLocal(known);
    // Its answer was lost, and meanwhile it arrived and wasn't accepted.
    jobs
      .filter(({ id }) => known.refused.some((one) => one.id === id))
      .forEach((job) => {
        job.stop.abort();
        drop(job);
      });
    // Somebody else removed it, after it had arrived or while nothing was on its way.
    jobs
      .filter(({ id, state }) => id !== undefined && state !== 'sending' && state !== 'removing')
      .filter(({ id }) => !known.files.some((one) => one.id === id))
      .forEach(drop);
    // The refusal says more than that it isn't there.
    const notAdded = view.notAdded.filter(({ id }) => !known.refused.some((one) => one.id === id));
    const isTooLate = known.timeOver && known.open && !known.sent;
    if (isTooLate) {
      notAdded.push(...view.notSent.map((name) => ({ name, why: 'TIME_OVER' as const })));
    }
    /** From now on, nobody can answer in another way either. */
    const hasJustEnded =
      known.timeOver && typeof view.known !== 'string' && !view.known.timeOver && !known.sent;
    const hasArrived = isArrival(known);
    const isBack = !known.sent && Boolean(wasSent) && !hasArrived;
    if (isBack || hasArrived) {
      // The next time they are sent, that is another delivery.
      press = crypto.randomUUID();
    }
    const isByOther =
      isBack && wish !== 'replace' && (known.returned === 'REPLACING' || isCancelled(known));
    const became = becameOf(known);
    // That somebody else answered stays true until there is another question.
    const isSaid = isCancelFailed || (view.answerProblem === 'answered') !== isAskedIn(known);
    set({
      ...{ known, notAdded, ...(news.length > 0 && { news }), ...afterDoubt(known, hasChanged) },
      ...(known.sent && { cameBack: false }),
      ...((!isSaid || !known.sent) && { answerProblem: undefined }),
      ...(isTooLate && { notSent: [] }),
      ...(isBack && { cameBack: true, justSent: false, notSent: [], problems: [] }),
      ...(hasArrived && { hasArrived, justSent: false, news: [], notSent: [], problems: [] }),
      ...(isByOther && { problems: [isCancelled(known) ? 'cancelled' : 'taken-back'] }),
      ...became,
    });
    if (became || !view.answering) {
      wish = undefined;
    }
    if (known.adding) {
      hooks.onAdding(known.adding.missing.length);
    }
    if (known.sent && !wasSent) {
      hooks.onSent();
    } else if (isBack || hasJustEnded) {
      hooks.onReturned();
    }
  }

  /**
   * Whether the practice got something since the list before. The list of what it has can get shorter
   * at the same time, so the newest of them says it.
   */
  const isArrival = ({ adding }: UploadedFiles) =>
    adding !== undefined &&
    typeof view.known !== 'string' &&
    newestIn(adding) > newestIn(view.known.adding);

  const newestIn = (adding: UploadedFiles['adding']) =>
    Math.max(0, ...(adding?.sent ?? []).map(({ at }) => Date.parse(at)));

  const isCancelled = ({ returned }: UploadedFiles) =>
    returned === 'CANCELLED' && !(typeof wish === 'object' && 'cancel' in wish);

  /** The files that this page has and somebody must look at now, or perhaps later. */
  function keepLocal({ files, sent }: UploadedFiles) {
    [...local.keys()]
      .filter((id) => !files.some((one) => one.id === id && !(sent && isSettled(one))))
      .forEach((id) => local.delete(id));
    const asked = files.filter(({ state }) => state === 'QUESTION').map(({ id }) => id);
    [...addresses]
      .filter(([id]) => !asked.includes(id))
      .forEach(([id, address]) => {
        URL.revokeObjectURL(address);
        addresses.delete(id);
      });
    asked
      .filter((id) => !addresses.has(id))
      .forEach((id) => {
        const file = local.get(id);
        const type = file && SHOWABLE[endingOf(file.name)];
        if (type) {
          addresses.set(id, URL.createObjectURL(file.slice(0, file.size, type)));
        }
      });
  }

  const isSettled = ({ state }: UploadedFile) => state === 'CONFIRMED' || state === 'PASSED';

  function stopJobs() {
    jobs.splice(0).forEach(({ stop }) => {
      stop.abort();
    });
  }

  /** @param isFolder what the browser says about something that was dropped */
  function whyNot(file: File, isFolder: boolean): NotAdded['why'] | undefined {
    const { known, files } = view;
    if (typeof known === 'string') {
      return undefined;
    }
    const { size, files: most, endings } = known.limits;
    const ending = endingOf(file.name);
    if (known.timeOver) {
      return 'TIME_OVER';
    }
    if (isFolder) {
      return 'FOLDER';
    }
    if (!endings.includes(ending)) {
      return ending === 'heic' || ending === 'heif' ? 'HEIC' : 'KIND';
    }
    if (file.size === 0) {
      return 'EMPTY';
    }
    if (files.length >= most) {
      return 'TOO_MANY';
    }
    return files.reduce((sum, one) => sum + one.size, file.size) > size ? 'TOO_LARGE' : undefined;
  }

  /** @param replaces the ID of the refused file that somebody chooses another one for */
  function choose(chosen: { file: File; isFolder: boolean }[], replaces?: string) {
    const { known } = view;
    if (typeof known === 'string' || !known.open || view.sending) {
      return;
    }
    set({ news: [], notAdded: [], problems: [] });
    const notAdded: NotAdded[] = [];
    const begun: Job[] = [];
    const { partSize } = known.limits;
    for (const { file, isFolder } of chosen) {
      const isHere = jobs.some(
        ({ file: { name, size, lastModified }, state }) =>
          state !== 'changed' &&
          state !== 'removing' &&
          name === file.name &&
          size === file.size &&
          lastModified === file.lastModified,
      );
      const before = isHere ? undefined : beforeOf(file, known.files);
      if (isHere || (before && before.state !== 'UPLOADING')) {
        notAdded.push({ name: file.name, why: 'TWICE' });
        continue;
      }
      const why = before ? undefined : whyNot(file, isFolder);
      if (why) {
        notAdded.push({ name: file.name, why });
        continue;
      }
      if (before) {
        // The one that couldn't be read any more, if this page had it.
        jobs.filter(({ id }) => id === before.id).forEach(drop);
      }
      const job: Job = {
        key: crypto.randomUUID(),
        file,
        // Known from now on, so that the page shows it once.
        ...(before && { id: before.id, before }),
        isContinued: false,
        arrived: new Set(),
        onTheWay: new Map(),
        state: 'sending',
        stop: new AbortController(),
        partSize,
        isAsked: false,
        // One is enough to take its place.
        replaces: begun.length === 0 ? replaces : undefined,
      };
      jobs.push(job);
      begun.push(job);
      refresh();
    }
    set({ notAdded: [...notAdded, ...view.notAdded] });
    void look();
    void begin(begun, partSize);
  }

  /**
   * What the server has of a file that is chosen now, perhaps. It keeps names without what nobody
   * sees, so the same name can look different here. Where only the letters are the same, it can be
   * another file, so nothing is said or done about that one unless there is something to compare.
   */
  function beforeOf(file: File, known: UploadedFile[]) {
    const same = known.filter(
      ({ id, size, modified }) =>
        size === file.size &&
        modified === file.lastModified &&
        !removed.has(id) &&
        !jobs.some((job) => job.id === id && job.state !== 'changed' && job.state !== 'removing'),
    );
    const name = cleaned(file.name);
    return (
      same.find((one) => one.name === file.name) ??
      same.find((one) => one.name === name) ??
      same.find(
        (one) =>
          one.state === 'UPLOADING' &&
          one.begun.length > 0 &&
          lettersOf(one.name) === lettersOf(file.name),
      )
    );
  }

  async function remove(key: string) {
    const isSent = typeof view.known !== 'string' && Boolean(view.known.sent);
    if (
      view.sending ||
      (isSent && (view.removing ?? view.confirming) !== undefined) ||
      view.answering
    ) {
      return;
    }
    const job = jobs.find((one) => one.key === key);
    const shownNow = view.files.find((one) => one.key === key);
    // After "Send records" this page knows a file only by what the server calls it.
    const id = job ? job.id : shownNow?.id;
    const name = shownNow?.name ?? '';
    if (job) {
      job.stop.abort();
      job.onTheWay.clear();
    }
    set({ news: [], notAdded: [], problems: [], answerProblem: undefined });
    if (id === undefined) {
      // The server may know it already, without having been able to say so.
      if (job) {
        drop(job);
        refresh();
        if (job.isAsked) {
          void forget(job);
        }
      }
      return;
    }
    if (job) {
      job.state = 'removing';
    }
    removed.add(id);
    changes++;
    set({ removing: isSent ? key : undefined });
    const answer = await removeFile(link, id).catch(() => undefined);
    if (isOver()) {
      return;
    }
    if (answer?.is === 'not-signed-in') {
      close();
      return;
    }
    changes++;
    if (job) {
      drop(job);
    }
    if (answer?.is !== 'yes' && answer?.is !== 'not-found') {
      // The server still has it, so the page shows it.
      removed.delete(id);
      const why = answer ? (answer.is === 'last-file' ? 'KEPT_LAST' : 'KEPT') : 'NOT_REMOVED';
      set({ notAdded: [{ name, why }] });
    }
    refresh();
    await look();
    set({ removing: undefined });
  }

  /** The same press gives the same file, so that it can be removed. Otherwise its time ends it. */
  async function forget({ key, file, replaces }: Job) {
    const { signal } = all;
    try {
      const { data } = await yes((now) => addFile(link, key, file, replaces, now), signal);
      signal.throwIfAborted();
      removed.add(data.file);
      changes++;
      await patiently(() => removeFile(link, data.file), signal);
      changes++;
    } catch {
      // The list says what there is.
    }
    await look();
  }

  async function leaveOut(id: string) {
    const name = view.refused.find((one) => one.id === id)?.name ?? '';
    if (view.sending) {
      return;
    }
    set({ news: [], notAdded: [], problems: [] });
    const answer = await leaveOutFile(link, id).catch(() => undefined);
    if (isOver()) {
      return;
    }
    changes++;
    if (answer?.is === 'not-signed-in') {
      close();
      return;
    }
    if (answer?.is === 'yes') {
      keep(answer.data);
      set({ leftOut: view.leftOut + 1 });
      later();
      return;
    }
    if (answer === undefined || answer.is === 'last-file') {
      set({ notAdded: [{ name, why: answer ? 'LAST' : 'NOT_LEFT_OUT' }] });
    }
    await look();
  }

  /** After the time of the Request, nobody can go on without a file. What is so then, the next list says. */
  const isNothingLeft = ({ timeOver, open, files }: UploadedFiles) =>
    timeOver && open && files.length === 0;

  /** What becomes of the refused files after "Send records". The next list says what it led to. */
  async function answerAbout(
    wanted: NonNullable<typeof wish>,
    ask: () => Promise<Decided<UploadedFiles>>,
  ) {
    const isOpen = () => wish !== undefined;
    if (view.answering) {
      return;
    }
    wish = wanted;
    const isCancel = typeof wanted !== 'string' && 'cancel' in wanted;
    isCancelFailed = false;
    set({ answering: true, answerProblem: undefined, news: [] });
    const answer = await ask().catch((e: unknown) => ({
      is: e instanceof TooManyCalls ? ('too-busy' as const) : ('lost' as const),
    }));
    if (isOver()) {
      return;
    }
    changes++;
    // Nothing else on the page says it, so it stays until somebody presses again.
    isCancelFailed = isCancel;
    switch (answer.is) {
      case 'not-signed-in':
        close();
        return;
      case 'yes':
        keep(answer.data);
        // Something else is asked by now.
        set({ answering: false, ...(isOpen() && { answerProblem: 'changed' }) });
        wish = undefined;
        if (isNothingLeft(answer.data)) {
          await look();
        } else {
          later();
        }
        return;
      case 'too-busy':
      case 'lost':
      case 'last-file':
        set({ answering: false, answerProblem: answer.is });
        break;
      default:
        set({ answering: false, answerProblem: 'changed' });
    }
    await look();
  }

  /** @param ids of those that somebody saw. One that is refused at this moment is asked about later */
  const sendOthers = (ids: string[]) =>
    answerAbout({ without: ids }, async () => {
      let last: Decided<UploadedFiles> = { is: 'not-found' };
      for (const id of ids) {
        const answer = await leaveOutFile(link, id);
        if (answer.is === 'yes') {
          last = answer;
          if (!answer.data.sent) {
            // Somebody else took them back, and decides about the rest.
            break;
          }
        } else if (answer.is !== 'not-found') {
          return answer;
        }
      }
      return last;
    });

  const takeBack = () => answerAbout('replace', () => takeBackFiles(link));

  /** Nothing is sent after all. Only what somebody saw, and no later sending. */
  const cancel = (at: string) => answerAbout({ cancel: at }, () => cancelSending(link, at));

  /** Whoever opened a file is asked whose it is. */
  function open(key: string) {
    const id = view.files.find((one) => one.key === key)?.id;
    if (id !== undefined) {
      opened.add(id);
      set({ turnedTo: { key } });
    }
  }

  /** What somebody says about one file: that it is the patient's, that it isn't, or to ask again. */
  async function confirm(key: string, what: 'theirs' | 'not-theirs' | 'again') {
    const id = view.files.find((one) => one.key === key)?.id;
    if (id === undefined || (view.confirming ?? view.removing) !== undefined || view.sending) {
      return;
    }
    const isSent = typeof view.known !== 'string' && Boolean(view.known.sent);
    const name = view.name.trim();
    if (isSent && what === 'theirs' && !name) {
      doubt = undefined;
      set({ confirmProblem: { is: 'name-missing' } });
      return;
    }
    doubt = { key, id, isAgain: what === 'again', isShown: false };
    const counted = answerWhose(key, id, what, isSent && what === 'theirs' ? name : undefined);
    answerOnItsWay = { id, counted };
    await counted;
    answerOnItsWay = undefined;
  }

  /** @returns whether it counted */
  async function answerWhose(
    key: string,
    id: string,
    what: 'theirs' | 'not-theirs' | 'again',
    name: string | undefined,
  ) {
    // What the page calls it stays the same, also once it is a card that says it was deleted.
    keys.set(id, key);
    set({
      ...{ confirming: key, confirmProblem: undefined, answerProblem: undefined },
      ...{ news: [], notAdded: [], problems: [] },
    });
    const answer = await (
      what === 'again' ? askAgainAbout(link, id) : confirmFile(link, id, what === 'theirs', name)
    ).catch((e: unknown) => ({
      is: e instanceof TooManyCalls ? ('too-busy' as const) : ('lost' as const),
    }));
    if (isOver()) {
      return false;
    }
    changes++;
    switch (answer.is) {
      case 'not-signed-in':
        close();
        return false;
      case 'yes':
        // Whoever said it hears it at the file, where the keyboard goes on.
        set({ confirming: undefined, turnedTo: { key } });
        keep(answer.data);
        set({ news: view.news.filter((one) => one.id !== id) });
        if (isNothingLeft(answer.data)) {
          await look();
        } else {
          later();
        }
        return true;
      case 'file-answered':
        set({ confirming: undefined, confirmProblem: { is: 'answered' } });
        break;
      case 'name-missing':
      case 'name-too-long':
      case 'lost':
      case 'too-busy':
        set({ confirming: undefined, confirmProblem: { is: answer.is } });
        break;
      default:
        set({ confirming: undefined, confirmProblem: { is: 'changed' } });
    }
    await look();
    return false;
  }

  async function send() {
    if (view.sending || typeof view.known === 'string' || !view.known.open) {
      return;
    }
    set({ sending: true, problems: [] });
    // Nobody vouches for what a colleague said and this page didn't show.
    const confirmed = view.files.flatMap(({ id, state }) =>
      id !== undefined && state === 'confirmed' ? [id] : [],
    );
    if (answerOnItsWay) {
      const { id, counted } = answerOnItsWay;
      const hasCounted = await counted;
      if (isOver()) {
        return;
      }
      if (!hasCounted) {
        // The page says what became of it.
        set({ sending: false });
        return;
      }
      if (
        !confirmed.includes(id) &&
        view.files.some((one) => one.id === id && one.state === 'confirmed')
      ) {
        confirmed.push(id);
      }
    }
    set({ confirmProblem: undefined });
    const isWhole = () => view.files.every(isArrived);
    if (!isWhole()) {
      // A colleague can have finished it on another computer.
      await look();
      if (isOver()) {
        return;
      }
    }
    const { files, refused, known, kind } = view;
    const isAdding = typeof known !== 'string' && known.adding !== undefined;
    const name = view.name.trim();
    const problems: SendProblem[] = [
      ...(files.length === 0
        ? (['no-files'] as const)
        : // What was somebody else's is answered, so it stops nothing.
          refused.some(({ leftOut, why }) => !leftOut && why !== 'NOT_THEIRS')
          ? (['refused'] as const)
          : []),
      ...(files.some(({ state }) => state === 'question') ? (['waiting'] as const) : []),
      ...(isWhole() ? [] : (['unfinished'] as const)),
      ...(name ? [] : (['name-missing'] as const)),
      // Nobody is asked what a missing file is.
      ...(kind || isAdding ? [] : (['kind-missing'] as const)),
    ];
    if (problems.length > 0 || typeof known === 'string' || !known.open) {
      set({ sending: false, problems });
      return;
    }
    // Those that somebody saw here, and no other ones. The list can be older than the last of them.
    const ids = new Set([
      ...known.files.map(({ id }) => id),
      ...jobs.flatMap(({ id, state }) => (id !== undefined && state === 'arrived' ? [id] : [])),
    ]);
    const answer = await sendRecords(link, {
      ...{ press, name },
      ...(kind && !isAdding && { kind }),
      files: [...ids].filter((id) => !removed.has(id)),
      confirmedFiles: confirmed,
    }).catch((e: unknown) => (e instanceof TooManyCalls ? 'too-busy' : 'not-sent'));
    if (isOver()) {
      return;
    }
    changes++;
    if (typeof answer === 'string') {
      set({ sending: false, problems: [answer] });
      return;
    }
    switch (answer.is) {
      case 'yes':
        press = crypto.randomUUID();
        set({ sending: false, justSent: Boolean(answer.data.sent) });
        keep(answer.data);
        if (!answer.data.sent && !view.hasArrived) {
          // It had arrived before, and then somebody else stopped it.
          set({ problems: [whyBack(answer.data)] });
        }
        later();
        return;
      case 'not-signed-in':
        close();
        return;
      case 'files-refused':
        // The check ended just now.
        set({ sending: false, problems: ['refused'] });
        break;
      case 'files-waiting':
        set({ sending: false, problems: ['waiting'] });
        break;
      case 'files-changed':
      case 'name-missing':
      case 'name-too-long':
        set({ sending: false, problems: [answer.is] });
        break;
      case 'files-not-ready':
        set({ sending: false, problems: ['unfinished'] });
        break;
      case 'upload-limit':
        set({ sending: false, problems: ['send-limit'], sendAt: answer.nextAt });
        break;
      default:
        set({ sending: false });
    }
    await look();
  }

  const whyBack = ({ returned }: UploadedFiles): SendProblem => {
    if (returned === 'CANCELLED') {
      return 'cancelled';
    }
    return returned === 'REPLACING' ? 'taken-back' : 'files-changed';
  };

  function onLeave(event: BeforeUnloadEvent) {
    const { known, files, sending } = view;
    const isUnsent = typeof known !== 'string' && known.open && files.some(isArrived);
    if (isRunning() || sending || isUnsent) {
      event.preventDefault();
    }
  }
  window.addEventListener('beforeunload', onLeave);
  document.addEventListener('visibilitychange', onVisible);
  void look();

  return {
    now: () => view,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    /** Whatever is on its way ends, and nothing of it is known here any more. */
    stop: () => {
      clearTimeout(next);
      window.removeEventListener('beforeunload', onLeave);
      document.removeEventListener('visibilitychange', onVisible);
      stopJobs();
      addresses.forEach((address) => {
        URL.revokeObjectURL(address);
      });
      addresses.clear();
      local.clear();
      set({ known: 'loading', news: [], notAdded: [], notSent: [], name: '', problems: [] });
      all.abort();
    },
    look: () => {
      void look();
    },
    lookAgain: () => {
      set({ known: 'loading' });
      void look();
    },
    choose,
    remove: (key: string) => {
      void remove(key);
    },
    leaveOut: (id: string) => {
      void leaveOut(id);
    },
    sendOthers: (ids: string[]) => {
      void sendOthers(ids);
    },
    takeBack: () => {
      void takeBack();
    },
    /** @param at when it was sent */
    cancel: (at: string) => {
      void cancel(at);
    },
    open,
    confirm: (key: string, isTheirs: boolean) => {
      void confirm(key, isTheirs ? 'theirs' : 'not-theirs');
    },
    askAgain: (key: string) => {
      void confirm(key, 'again');
    },
    tryAgain: (key: string) => {
      const job = jobs.find((one) => one.key === key);
      const { known } = view;
      if (job?.state === 'failed' && typeof known !== 'string') {
        job.state = 'sending';
        job.stop = new AbortController();
        refresh();
        void begin([job], known.limits.partSize);
      }
    },
    setName: (name: string) => {
      const is = view.confirmProblem?.is;
      const isAboutName = is === 'name-missing' || is === 'name-too-long';
      set({ name, ...(isAboutName && { confirmProblem: undefined }) });
    },
    setKind: (kind: DeliveryKind) => {
      set({ kind });
    },
    send: () => {
      void send();
    },
    /** From the page that says what arrived. */
    addMissing: () => {
      set({ hasArrived: false });
    },
  };
}

export type UploadStore = ReturnType<typeof createUploads>;
