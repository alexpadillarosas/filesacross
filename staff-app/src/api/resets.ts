import { api } from './client';
import type { components } from './generated/staff';
import { isReset, type Person, type Place } from './people';
import { sessionChanged } from './sessionChanged';

const REASONS = [
  'not-allowed',
  'not-found',
  'call-needed',
  'number-not-checked',
  'address-hopeless',
  'practice-suspended',
  'temporarily-unavailable',
] as const;
/** With "not-allowed", the person or whoever asks has another role than the page showed. */
export type ResetProblem = (typeof REASONS)[number];
/** Too many links were sent. Nothing was sent, and the next one can go at this moment. */
export interface ResetLimit {
  nextAt: string;
}
export type ResetResult =
  /** As the person is now. After an outdated press nothing was done. */
  { person: Person } | ResetProblem | ResetLimit | 'session-changed';

/**
 * Also sends another link. It names what the page shows, so that a lost answer or another window
 * never does it twice. Rejects when the server didn't decide.
 */
export async function resetPerson({ practice, own }: Place, person: Person): Promise<ResetResult> {
  const request = {
    params: { path: { practice, person: person.id } },
    body: { timesSent: person.timesSent, open: isReset(person) },
    signal: AbortSignal.timeout(20_000),
  };
  const { data, error } = own
    ? await api.POST('/api/staff/practices/{practice}/team/people/{person}/reset', request)
    : await api.POST('/api/staff/practices/{practice}/people/{person}/reset', request);
  if (data?.id) {
    return { person: data };
  }
  if (error && 'nextAt' in error) {
    return { nextAt: error.nextAt };
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return reason;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** What the Super Admin sees before resetting a Practice Admin. */
export interface ResetOverview {
  practiceName: string;
  person: Person;
  /** The number to call. Without one, nobody can be reset. */
  checkedPhone?: string;
  /** The practice has another number now, which nobody has checked. */
  phoneChanged: boolean;
  /** Missing without a recorded call that counts now. */
  callCountsUntil?: string;
}

type OverviewProblem = 'not-allowed' | 'not-found' | 'session-changed';

function problemOf(error: { code: string } | undefined): OverviewProblem {
  if (error?.code === 'not-allowed' || error?.code === 'not-found') {
    return error.code;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't answer. */
export async function findReset(
  practice: string,
  person: string,
  signal: AbortSignal,
): Promise<ResetOverview | OverviewProblem> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/people/{person}/reset', {
    params: { path: { practice, person } },
    signal,
  });
  return data?.person ? data : problemOf(error);
}

/** What must be corrected in a call. */
export type WrongCall = components['schemas']['WrongCall'];

/** Rejects when the server didn't decide. Trying again records nothing twice. */
export async function recordResetCall(
  practice: string,
  person: string,
  call: { numberCalled: string; confirmed: boolean },
): Promise<ResetOverview | { wrong: WrongCall[] } | 'number-not-checked' | OverviewProblem> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/people/{person}/reset/call',
    {
      params: { path: { practice, person } },
      body: call,
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (data?.person) {
    return data;
  }
  if (error && 'wrong' in error && error.wrong.length > 0) {
    return { wrong: error.wrong };
  }
  return error?.code === 'number-not-checked' ? error.code : problemOf(error);
}
