import { api } from './client';
import type { components } from './generated/staff';
import type { OpenMark } from './openRequests';
import type { WrongPauseDay } from './pauses';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** One thing to do. Only "patient", "callName" and "phone" can be about a Patient or Signer. */
export type Task = Schemas['Task'];
export type Need = Schemas['Need'];
export type TaskReason = Schemas['TaskReason'];
/** Everything that this person can do now, in the order in which to do it. */
export type NeedsYou = Schemas['NeedsYou'];
/** Whom to phone about one Request, and until when that was put off. */
export type WaitingCall = Schemas['WaitingCall'];
/** Why nobody can put a call off until this day, and which days are possible. */
export type WrongCallDay = WrongPauseDay;

type Refused = 'practice-suspended' | 'session-changed';

async function refused(
  error: Parameters<typeof refusalOf>[0],
  practice: string,
  email: string,
  signal: AbortSignal,
): Promise<Refused> {
  const { result } = await refusalOf(error, practice, email, signal);
  if (result === 'session-changed' || result === 'practice-suspended') {
    return result;
  }
  // The own practice is always there.
  throw new Error('No useful answer');
}

/** Rejects when the server didn't answer. */
export async function findNeedsYou(
  practice: string,
  /** Of whoever is signed in. */
  email: string,
  signal: AbortSignal,
): Promise<NeedsYou | Refused> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/needs-you', {
    params: { path: { practice } },
    signal,
  });
  return data?.tasks ? data : refused(error, practice, email, signal);
}

/** Whether anything of it changed, without what it was. As above. */
export async function findNeedsYouMark(
  practice: string,
  email: string,
  signal: AbortSignal,
): Promise<OpenMark | Refused> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/needs-you/mark', {
    params: { path: { practice } },
    signal,
  });
  return data?.askAgainSeconds ? data : refused(error, practice, email, signal);
}

export type CallResult =
  | { result: 'done' }
  | { result: 'day-wrong'; wrong: WrongCallDay }
  | { result: 'request-changed' | 'temporarily-unavailable' | 'not-found' | 'practice-suspended' }
  | { result: 'limit'; nextAt: string }
  | { result: 'session-changed' };

const REFUSALS = ['request-changed', 'temporarily-unavailable'] as const;

/** Rejects when the server didn't decide. The same can be asked again: nothing happens twice. */
export async function callAgain(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  call: Pick<WaitingCall, 'about' | 'version'>,
  /** As it was typed. */
  day: string,
): Promise<CallResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/call-again',
    {
      params: { path: { practice, request } },
      body: { pressedBy, about: call.about, version: call.version, day },
      signal,
    },
  );
  if (response.status === 204) {
    return { result: 'done' };
  }
  if (error && 'why' in error && error.first && error.last) {
    const { why, first, last } = error;
    return { result: 'day-wrong', wrong: { why, first, last } };
  }
  return refusedCall(error, practice, pressedBy, signal);
}

/** "Done, I told them", about the calls that the page showed. As above. */
export async function tellDone(
  practice: string,
  request: string,
  pressedBy: string,
  calls: string[],
): Promise<CallResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/told',
    { params: { path: { practice, request } }, body: { pressedBy, calls }, signal },
  );
  return response.status === 204
    ? { result: 'done' }
    : refusedCall(error, practice, pressedBy, signal);
}

async function refusedCall(
  error: Parameters<typeof refusalOf>[0],
  practice: string,
  pressedBy: string,
  signal: AbortSignal,
): Promise<CallResult> {
  const known = REFUSALS.find((one) => error && 'code' in error && one === error.code);
  return known ? { result: known } : refusalOf(error, practice, pressedBy, signal);
}
