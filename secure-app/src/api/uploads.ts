import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** The files so far, or what was sent. The names are private, so they are only ever kept in memory. */
export type UploadedFiles = Schemas['UploadedFiles'];
export type UploadedFile = Schemas['UploadedFile'];
/** One that wasn't accepted. Nothing else of it is left. */
export type RefusedFile = Schemas['RefusedFile'];
export type RefusedWhy = Schemas['RefusedWhy'];
/** What came of comparing a file with the patient. It never says what was found. */
export type Compared = Schemas['Compared'];
export type DeliveryKind = Schemas['DeliveryKind'];
export type Why = Schemas['Why'];

const NO = [
  'not-signed-in',
  'not-found',
  'uploads-off',
  'files-closed',
  'file-refused',
  'upload-limit',
  'file-changed',
  'file-stuck',
  'parts-missing',
  'files-changed',
  'files-refused',
  'files-waiting',
  'file-answered',
  'last-file',
  'files-not-ready',
  'name-missing',
  'name-too-long',
] as const;

/** What the server decided. Everything else is an error, after which asking again can help. */
export type No = (typeof NO)[number];
export type Decided<T> =
  { is: 'yes'; data: T } | { is: No; why?: Why; nextAt?: string; parts?: number[] };

/** The server can wait for its store, which takes longer than the rest. */
const LONGEST_WAIT = 40_000;

const signalOf = (signal?: AbortSignal) => {
  const timeout = AbortSignal.timeout(LONGEST_WAIT);
  return signal ? AbortSignal.any([signal, timeout]) : timeout;
};

/** The server answered, and that says neither yes nor no. */
export class NoDecision extends Error {
  /** Whether it, or its store, is away for a while. Asking again helps then, and rarely otherwise. */
  readonly isAway: boolean;

  constructor({ status }: Response) {
    super(`No useful answer: ${String(status)}`);
    this.isAway = status >= 502 && status <= 504;
  }
}

/**
 * Rejects when the server didn't decide, with {@link TooManyCalls} or {@link NoDecision} when it
 * answered, and with another error when the connection was lost.
 */
async function decided<T>(
  call: Promise<{ data?: T; error?: { code: string }; response: Response }>,
): Promise<Decided<T>> {
  const { data, error, response } = await call;
  if (response.ok) {
    return { is: 'yes', data: data as T };
  }
  if (error?.code === 'too-many-calls') {
    throw new TooManyCalls(response);
  }
  const no = NO.find((one) => one === error?.code);
  if (!no) {
    throw new NoDecision(response);
  }
  return { ...(error as Partial<Schemas['UploadProblem']>), is: no };
}

export const seeFiles = (link: string, signal: AbortSignal) =>
  decided(
    api.POST('/api/visitor/links/{link}/files', {
      params: { path: { link } },
      signal: signalOf(signal),
    }),
  );

/**
 * @param press made once for one file, and the same whenever this is asked again
 * @param replaces the ID of the refused file that it takes the place of
 */
export const addFile = (
  link: string,
  press: string,
  file: File,
  replaces: string | undefined,
  signal: AbortSignal,
) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/add', {
      params: { path: { link } },
      body: {
        ...{ press, name: file.name, size: file.size, modified: file.lastModified },
        ...(replaces !== undefined && { replaces }),
      },
      signal: signalOf(signal),
    }),
  );

export interface PartSum {
  number: number;
  checksum: string;
}

/**
 * Whether it is the same file as the one that was begun, and what of it needn't be sent again.
 *
 * @param replaces as for a new file
 */
export const continueFile = (
  link: string,
  file: string,
  parts: PartSum[],
  replaces: string | undefined,
  signal: AbortSignal,
) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/continue', {
      params: { path: { link, file } },
      body: { parts, ...(replaces !== undefined && { replaces }) },
      signal: signalOf(signal),
    }),
  );

/** Where to send one part. It is a secret, and works for a few minutes. */
export const addressOf = (link: string, file: string, part: PartSum, signal: AbortSignal) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/part', {
      params: { path: { link, file } },
      body: part,
      signal: signalOf(signal),
    }),
  );

export const finishFile = (link: string, file: string, signal: AbortSignal) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/finish', {
      params: { path: { link, file } },
      signal: signalOf(signal),
    }),
  );

export const removeFile = (link: string, file: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/remove', {
      params: { path: { link, file } },
      signal: signalOf(),
    }),
  );

/** The others can be sent without this refused one. */
export const leaveOutFile = (link: string, file: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/leave-out', {
      params: { path: { link, file } },
      signal: signalOf(),
    }),
  );

/** What was sent is a draft again, so that refused files can be replaced. Only while that is asked. */
export const takeBackFiles = (link: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/take-back', {
      params: { path: { link } },
      signal: signalOf(),
    }),
  );

/**
 * Whose the file is, says somebody who looked into it. Only while that is asked.
 *
 * @param name only needed for a yes after the files were sent
 */
export const confirmFile = (link: string, file: string, theirs: boolean, name?: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/confirm', {
      params: { path: { link, file } },
      body: { theirs, ...(name !== undefined && { name }) },
      signal: signalOf(),
    }),
  );

/** A yes is taken back, before it is sent. */
export const askAgainAbout = (link: string, file: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/{file}/ask-again', {
      params: { path: { link, file } },
      signal: signalOf(),
    }),
  );

/** What was sent is a draft again, whatever is asked. Only what was sent at this moment. */
export const cancelSending = (link: string, sentAt: string) =>
  decided(
    api.POST('/api/visitor/links/{link}/files/cancel', {
      params: { path: { link } },
      body: { sentAt },
      signal: signalOf(),
    }),
  );

/** @param given with a press that is the same whenever this is asked again, so it never counts twice */
export const sendRecords = (link: string, given: Schemas['SendRequest']) =>
  decided(
    api.POST('/api/visitor/links/{link}/send', {
      params: { path: { link } },
      body: given,
      signal: signalOf(),
    }),
  );

/** After so long without any progress, the connection is gone, even when nobody says so. */
const STALLED = 60_000;

/**
 * Sends one part straight to the store. Only the store knows whether it arrived, so "true" is no
 * more than a reason to go on.
 *
 * @param checksum in the form that the store expects
 */
export function putPart(
  address: string,
  part: Blob,
  checksum: string,
  onProgress: (bytes: number) => void,
  signal: AbortSignal,
): Promise<boolean> {
  return new Promise((resolve) => {
    // "fetch" doesn't say how much was sent.
    const call = new XMLHttpRequest();
    let limit: ReturnType<typeof setTimeout> | undefined;
    const stop = () => {
      call.abort();
    };
    const isAlive = () => {
      clearTimeout(limit);
      limit = setTimeout(stop, STALLED);
    };
    call.upload.onprogress = ({ loaded }) => {
      isAlive();
      onProgress(loaded);
    };
    call.onloadend = () => {
      clearTimeout(limit);
      signal.removeEventListener('abort', stop);
      resolve(call.status >= 200 && call.status < 300);
    };
    signal.addEventListener('abort', stop);
    call.open('PUT', address);
    call.setRequestHeader('x-amz-checksum-sha256', checksum);
    isAlive();
    // A slice without a type, or the browser would add a header that nobody signed.
    call.send(part);
  });
}
