import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';
import type { SignerCheckResult } from './signedForms';

type Schemas = components['schemas'];

/** Everything that is on one form to sign on paper. */
export type PaperToSign = Schemas['PaperToSign'];
/** The scan that waits for somebody to confirm it. */
export type PaperScan = Schemas['PaperScan'];
/** What somebody signed on paper, as somebody of the practice typed it. */
export type PaperForm = Schemas['PaperForm'];
/** Why a scan can't be attached. */
export type WhyRefused = Schemas['Why'];
export type WrongPaper = Schemas['WrongPaper'];
export type WrongSigner = Schemas['WrongSigner'];
export type Authority = Schemas['Authority'];
/** What is typed from the paper, and said about the scan. */
export type TypedPaper = Omit<Schemas['ConfirmPaperRequest'], 'pressedBy'>;

const PATH = '/api/staff/practices/{practice}/requests/{request}/paper-form';

/** The server can wait for its store, which takes longer than the rest. */
const LONGEST_WAIT = 40_000;
/** For a whole scan on a slow line. The server gives it up before that. */
const WHOLE_SCAN = 7 * 60_000;
/** The server compares and copies the scan first, and can wait for both. */
const LONGEST_CONFIRM = 180_000;

const signalOf = (signal: AbortSignal) =>
  AbortSignal.any([signal, AbortSignal.timeout(LONGEST_WAIT)]);

const PRINT_REFUSALS = [
  'practice-not-checked',
  'request-changed',
  'entry-rejected',
  'entry-twice',
  'entry-rejected-signed',
  'entry-twice-signed',
] as const;

export type PrintResult = OpenResult<PaperToSign> | { result: (typeof PRINT_REFUSALS)[number] };

/** It is recorded as an opening. Rejects when the server didn't answer. */
export async function printForm(
  practice: string,
  request: string,
  email: string,
  closed: AbortSignal,
): Promise<PrintResult> {
  const signal = signalOf(closed);
  const { data, error } = await api.POST(`${PATH}/print`, {
    params: { path: { practice, request } },
    body: { pressedBy: email },
    signal,
  });
  if (data?.reference) {
    return { result: 'done', shown: data };
  }
  const reason = PRINT_REFUSALS.find((one) => one === error?.code);
  return reason ? { result: reason } : refusalOf(error, practice, email, signal);
}

/** Rejects when the server didn't answer. */
export async function findScan(
  practice: string,
  request: string,
  email: string,
  signal: AbortSignal,
): Promise<OpenResult<PaperScan>> {
  const { data, error } = await api.GET(PATH, {
    params: { path: { practice, request } },
    signal,
  });
  return data?.limits ? { result: 'done', shown: data } : refusalOf(error, practice, email, signal);
}

/** Changed: what is stored isn't what was confirmed. */
export type LookResult = OpenResult<Blob> | { result: 'changed' };

/** Each time is recorded as an opening. Rejects when the server didn't give all of it. */
export async function lookAtScan(
  practice: string,
  request: string,
  email: string,
  closed: AbortSignal,
): Promise<LookResult> {
  const signal = AbortSignal.any([closed, AbortSignal.timeout(WHOLE_SCAN)]);
  const { data, error } = await api.POST(`${PATH}/look`, {
    params: { path: { practice, request } },
    body: { pressedBy: email },
    parseAs: 'blob',
    signal,
  });
  if (data) {
    return { result: 'done', shown: data };
  }
  return error.code === 'signed-form-changed'
    ? { result: 'changed' }
    : refusalOf(error, practice, email, signal);
}

const CONFIRM_REFUSALS = [
  'form-signed',
  'request-changed',
  'files-changed',
  'entry-rejected',
  'entry-twice',
] as const;

export type ConfirmResult =
  | OpenResult<undefined>
  | {
      [Why in (typeof CONFIRM_REFUSALS)[number]]: { result: Why };
    }[(typeof CONFIRM_REFUSALS)[number]]
  /** Newest: the version that counts, when an older one was typed. */
  | { result: 'version'; why: Schemas['WhyVersion'] | undefined; newest: number | undefined }
  | { result: 'wrong'; paper: WrongPaper[]; signer: WrongSigner[] };

/**
 * Rejects when nobody knows what the server decided. The same can then be sent again, and is saved
 * only once.
 */
export async function confirmScan(
  practice: string,
  request: string,
  email: string,
  typed: TypedPaper,
): Promise<ConfirmResult> {
  const signal = AbortSignal.timeout(LONGEST_CONFIRM);
  const { error, response } = await api.POST(`${PATH}/confirm`, {
    params: { path: { practice, request } },
    body: { pressedBy: email, ...typed },
    signal,
  });
  if (response.status === 204) {
    return { result: 'done', shown: undefined };
  }
  // Only these two come with more than the code.
  const more: Partial<Schemas['PaperProblem']> = error ?? {};
  if (more.code === 'paper-version') {
    return { result: 'version', why: more.why, newest: more.newest };
  }
  if (more.code === 'paper-wrong') {
    return { result: 'wrong', paper: more.wrong ?? [], signer: more.who ?? [] };
  }
  const reason = CONFIRM_REFUSALS.find((one) => one === error?.code);
  return reason ? { result: reason } : refusalOf(error, practice, email, signal);
}

const CHECK_REFUSALS = ['signer-check-changed', 'pack-sent', 'pack-ended'] as const;

/** As recordSignerCheck, for whoever signed this one Request on paper. */
export async function recordPaperSignerCheck(
  practice: string,
  request: string,
  email: string,
  version: number,
  seen: string,
): Promise<SignerCheckResult> {
  const signal = AbortSignal.timeout(20_000);
  const { data, error } = await api.POST(`${PATH}/signer-check`, {
    params: { path: { practice, request } },
    body: { version, typedBy: email, seen },
    signal,
  });
  if (data?.version !== undefined) {
    return { result: 'done', shown: data };
  }
  if (error && 'why' in error) {
    return { result: 'wrong', why: error.why };
  }
  const refusal = CHECK_REFUSALS.find((one) => one === error?.code);
  return refusal ? { result: refusal } : refusalOf(error, practice, email, signal);
}

const NO = [
  'uploads-off',
  'files-closed',
  'file-refused',
  'upload-limit',
  'file-changed',
  'file-stuck',
  'parts-missing',
] as const;

/** What the server decided about sending a scan. Everything else is an error. */
export type Decided<T> =
  | { is: 'yes'; data: T }
  | {
      is: (typeof NO)[number];
      why?: Schemas['Why'];
      nextAt?: string;
      parts?: number[];
    }
  | { is: 'refused'; by: Exclude<OpenResult<never>, { result: 'done' }> };

/** Rejects when the server didn't decide. Asking again can help then. */
async function decided<T>(
  call: Promise<{ data?: T; error?: { code: string }; response: Response }>,
  { practice, email, signal }: { practice: string; email: string; signal: AbortSignal },
): Promise<Decided<T>> {
  const { data, error, response } = await call;
  if (response.ok) {
    return { is: 'yes', data: data as T };
  }
  const no = NO.find((one) => one === error?.code);
  return no
    ? { ...(error as Partial<Schemas['UploadProblem']>), is: no }
    : { is: 'refused', by: await refusalOf(error, practice, email, signal) };
}

interface PartSum {
  number: number;
  checksum: string;
}

/** Everything that sends one scan, for one Request. */
export function scanCalls(practice: string, request: string, email: string) {
  const path = { practice, request };
  const as = (signal: AbortSignal) => ({ practice, email, signal });
  return {
    /** @param press made once for one file, and the same whenever this is asked again */
    add(press: string, file: File, closed: AbortSignal) {
      const signal = signalOf(closed);
      const { name, size, lastModified: modified } = file;
      const body = { pressedBy: email, press, name, size, modified };
      return decided(api.POST(`${PATH}/files/add`, { params: { path }, body, signal }), as(signal));
    },
    /** Whether it is the one that was begun, and what of it needn't be sent again. */
    goOn(file: string, parts: PartSum[], closed: AbortSignal) {
      const signal = signalOf(closed);
      return decided(
        api.POST(`${PATH}/files/{file}/continue`, {
          params: { path: { ...path, file } },
          body: { pressedBy: email, parts },
          signal,
        }),
        as(signal),
      );
    },
    /** Where to send one part. It is a secret, and works for a few minutes. */
    addressOf(file: string, body: PartSum, closed: AbortSignal) {
      const signal = signalOf(closed);
      return decided(
        api.POST(`${PATH}/files/{file}/part`, {
          params: { path: { ...path, file } },
          body: { pressedBy: email, ...body },
          signal,
        }),
        as(signal),
      );
    },
    finish(file: string, closed: AbortSignal) {
      const signal = signalOf(closed);
      return decided(
        api.POST(`${PATH}/files/{file}/finish`, {
          params: { path: { ...path, file } },
          body: { pressedBy: email },
          signal,
        }),
        as(signal),
      );
    },
    remove(file: string) {
      const signal = AbortSignal.timeout(LONGEST_WAIT);
      return decided(
        api.POST(`${PATH}/files/{file}/remove`, {
          params: { path: { ...path, file } },
          body: { pressedBy: email },
          signal,
        }),
        as(signal),
      );
    },
  };
}

/** One part is small, so after so long the connection is gone. */
const LONGEST_PART = 5 * 60_000;

/**
 * Sends one part straight to the store. Only the store knows whether it arrived, so "true" is no
 * more than a reason to go on.
 *
 * @param checksum in the form that the store expects
 */
export async function putPart(
  address: string,
  part: Blob,
  checksum: string,
  closed: AbortSignal,
): Promise<boolean> {
  const answer = await fetch(address, {
    method: 'PUT',
    // A slice without a type, or the browser would add a header that nobody signed.
    body: part,
    headers: { 'x-amz-checksum-sha256': checksum },
    ...{ cache: 'no-store', credentials: 'omit', redirect: 'error', referrerPolicy: 'no-referrer' },
    signal: AbortSignal.any([closed, AbortSignal.timeout(LONGEST_PART)]),
  }).catch(() => undefined);
  closed.throwIfAborted();
  return answer?.ok ?? false;
}
