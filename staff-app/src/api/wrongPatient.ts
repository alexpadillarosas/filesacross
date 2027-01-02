import { api } from './client';
import type { components } from './generated/staff';
import type { MoreFilesResult } from './moreFiles';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** Whose somebody says that a file is. */
export type FileAnswer = Schemas['FileAnswer'];
/** What became of it. */
export type BlockedAnswer = Schemas['BlockedAnswer'];
/** What the page showed, and what somebody answered. The server compares it with what it has. */
export type ShownForBlocking = Omit<Schemas['WrongPatientRequest'], 'pressedBy'>;

/** Nothing was blocked. */
const REFUSALS = [
  'files-changed',
  'additions-running',
  'answers-missing',
  'nothing-to-block',
  'temporarily-unavailable',
] as const;

export type BlockResult =
  | { result: 'done'; answer: BlockedAnswer }
  | {
      result: (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' | 'session-changed';
    };

/** Of the server. Each of its statements can wait for a few seconds: see LimitedTime.java. */
const LONGEST = 30_000;

/**
 * From the answer on, nobody gets the files that aren't the Patient's. Rejects when the server didn't
 * decide. Then they can be blocked all the same, and the same press counts once.
 */
export async function blockFiles(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  shown: ShownForBlocking,
): Promise<BlockResult> {
  const signal = AbortSignal.timeout(LONGEST);
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/wrong-patient',
    { params: { path: { practice, request } }, body: { ...shown, pressedBy }, signal },
  );
  if (data?.asked) {
    return { result: 'done', answer: data };
  }
  const known = REFUSALS.find((one) => one === error?.code);
  if (known) {
    return { result: known };
  }
  const { result } = await refusalOf(error, practice, pressedBy, signal);
  if (result === 'limit') {
    throw new Error('No useful answer');
  }
  return { result };
}

/** Nothing was changed. */
const NOT_ASKED = [
  'request-changed',
  'additions-running',
  'request-not-ready',
  'address-changed',
  'temporarily-unavailable',
  'practice-not-checked',
  'product-off',
] as const;

/** The Old Practice gets a new link for the right files. Once, however often somebody presses. */
export async function askForRightFiles(
  practice: string,
  request: string,
  pressedBy: string,
  shown: Omit<Schemas['RightFilesRequest'], 'pressedBy'>,
): Promise<MoreFilesResult> {
  const signal = AbortSignal.timeout(LONGEST);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/wrong-patient/ask',
    { params: { path: { practice, request } }, body: { ...shown, pressedBy }, signal },
  );
  if (response.status === 204) {
    return { result: 'done' };
  }
  const known = NOT_ASKED.find((one) => one === error?.code);
  return known ? { result: known } : refusalOf(error, practice, pressedBy, signal);
}
