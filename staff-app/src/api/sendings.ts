import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** What sending a Request needs, and whether it is about to leave. */
export type RequestSending = Schemas['RequestSending'];
/** Why a Request can't be sent, or wasn't. */
export type NotSent = Schemas['NotSent'];

/** Nothing was changed. */
const REFUSALS = [
  'request-changed',
  'address-changed',
  'request-not-ready',
  'request-sent',
  'request-ended',
  'temporarily-unavailable',
  'practice-not-checked',
  'product-off',
] as const;

export type SendingResult =
  | { result: 'done' }
  | { result: (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' }
  | { result: 'limit'; nextAt: string }
  | { result: 'session-changed' };

async function resultOf(
  { response, error }: { response: Response; error?: { code: string } },
  practice: string,
  pressedBy: string,
  signal: AbortSignal,
): Promise<SendingResult> {
  if (response.status === 204) {
    return { result: 'done' };
  }
  const known = REFUSALS.find((one) => one === error?.code);
  return known ? { result: known } : refusalOf(error, practice, pressedBy, signal);
}

/** Exactly as the page showed it. Rejects when the server didn't decide: it may leave all the same. */
export async function sendRequest(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  shown: { address: string; urgent: boolean; version: number },
): Promise<SendingResult> {
  const signal = AbortSignal.timeout(20_000);
  const answer = await api.POST('/api/staff/practices/{practice}/requests/{request}/send', {
    params: { path: { practice, request } },
    body: { pressedBy, ...shown },
    signal,
  });
  return resultOf(answer, practice, pressedBy, signal);
}

/** Works until it has really left. Rejects when the server didn't decide. */
export async function undoSending(
  practice: string,
  request: string,
  pressedBy: string,
  /** Of the sending that it undoes. */
  version: number,
): Promise<SendingResult> {
  const signal = AbortSignal.timeout(20_000);
  const answer = await api.POST('/api/staff/practices/{practice}/requests/{request}/undo', {
    params: { path: { practice, request } },
    body: { pressedBy, version },
    signal,
  });
  return resultOf(answer, practice, pressedBy, signal);
}

export type UnlockResult =
  | 'done'
  | 'request-changed'
  | 'temporarily-unavailable'
  | 'practice-suspended'
  | 'not-found'
  | 'session-changed';

/** The Old Practice can use its link again. Rejects when the server didn't decide. */
export async function unlockLink(
  practice: string,
  request: string,
  pressedBy: string,
  /** As the page showed it, so that a later lock stays. */
  lockedAt: string,
): Promise<UnlockResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/unlock',
    { params: { path: { practice, request } }, body: { pressedBy, lockedAt }, signal },
  );
  if (response.status === 204) {
    return 'done';
  }
  if (error?.code === 'request-changed' || error?.code === 'temporarily-unavailable') {
    return error.code;
  }
  const { result } = await refusalOf(error, practice, pressedBy, signal);
  if (result === 'limit') {
    throw new Error('No useful answer');
  }
  return result;
}
