import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenedRequest } from './requests';

type Schemas = components['schemas'];

/** So many characters a message can have. The server and the database have the same limit. */
export const LONGEST_MESSAGE = 1000;

/** What the page showed when somebody asked, because the server compares it. */
export type ShownForMoreFiles = Pick<
  Schemas['MoreFilesRequest'],
  'status' | 'since' | 'newest' | 'asked' | 'address' | 'endsAdditions'
>;

/** What was asked for, the newest first. A server that is older than this page doesn't say it. */
export const askedFilesOf = ({ askedFiles }: Partial<Pick<OpenedRequest, 'askedFiles'>>) =>
  askedFiles ?? [];

/** What is wrong with the message. */
const WRONG = ['message-missing', 'message-too-long'] as const;

/** Nothing was changed. */
const REFUSALS = [
  'request-changed',
  'files-changed',
  'additions-running',
  'request-not-ready',
  'address-changed',
  'temporarily-unavailable',
  'practice-not-checked',
  'product-off',
] as const;

export type MoreFilesResult =
  | { result: 'done' }
  | { result: (typeof WRONG)[number] }
  | { result: (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' }
  | { result: 'limit'; nextAt: string }
  | { result: 'session-changed' };

/**
 * The Old Practice gets a new link, and sees the message behind it. Rejects when the server didn't
 * decide: it can have been asked all the same.
 */
export async function askForMoreFiles(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  shown: ShownForMoreFiles,
  message: string,
  /** The same each time that this is sent, so that a lost answer asks nobody twice. */
  press: string,
): Promise<MoreFilesResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/more-files',
    {
      params: { path: { practice, request } },
      body: { ...shown, pressedBy, message, press },
      signal,
    },
  );
  if (response.status === 204) {
    return { result: 'done' };
  }
  const known = [...WRONG, ...REFUSALS].find((one) => one === error?.code);
  return known ? { result: known } : refusalOf(error, practice, pressedBy, signal);
}
