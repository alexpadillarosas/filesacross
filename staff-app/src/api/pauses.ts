import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** Why nobody can pause the reminders until this day, and which days are possible. */
export type WrongPauseDay = Required<Pick<Schemas['PauseDayProblem'], 'why' | 'first' | 'last'>>;

/** What somebody must say yes to, because the link would end too early for this pause. */
export type LongerLink = Required<Pick<Schemas['PauseLinkProblem'], 'linkEnds' | 'extendTo'>> & {
  /** The last day for which it can stay as it is. */
  latest?: string;
};

/** Nothing was changed. */
const REFUSALS = [
  'request-changed',
  'link-ended',
  'request-ended',
  'temporarily-unavailable',
] as const;

type Refused =
  | { result: (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' }
  | { result: 'limit'; nextAt: string }
  | { result: 'session-changed' };

export type PauseResult =
  | { result: 'done' }
  | { result: 'day-wrong'; wrong: WrongPauseDay }
  | { result: 'link-too-short'; link: LongerLink }
  | { result: 'reason-too-long' }
  | Refused;

/**
 * Until a day at the Old Practice, or until another one than before. Rejects when the server didn't
 * decide. The same can be asked again: nothing happens twice.
 */
export async function pauseReminders(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  asked: {
    /** As it was typed, like the reason. */
    until: string;
    reason: string;
    /** The pause on the page, so that nobody changes another one. */
    shown?: string | undefined;
    /** The last day of the longer link, once somebody said yes to it. */
    extendTo?: string | undefined;
  },
): Promise<PauseResult> {
  const signal = AbortSignal.timeout(20_000);
  const { until, reason, shown, extendTo } = asked;
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/pause',
    {
      params: { path: { practice, request } },
      body: {
        ...{ pressedBy, until, reason },
        ...(shown && { shownUntil: shown }),
        ...(extendTo && { extendTo }),
      },
      signal,
    },
  );
  if (response.status === 204) {
    return { result: 'done' };
  }
  if (error?.code === 'reason-too-long') {
    return { result: error.code };
  }
  if (error && 'why' in error && error.first && error.last) {
    const { why, first, last } = error;
    return { result: 'day-wrong', wrong: { why, first, last } };
  }
  if (error && 'extendTo' in error && error.linkEnds && error.extendTo) {
    const { linkEnds, extendTo, latest } = error;
    return { result: 'link-too-short', link: { linkEnds, extendTo, ...(latest && { latest }) } };
  }
  return refused(error, practice, pressedBy, signal);
}

/** Before its day. Rejects when the server didn't decide. */
export async function endPause(
  practice: string,
  request: string,
  pressedBy: string,
  /** The pause on the page, so that nobody ends another one. */
  shown: string,
): Promise<{ result: 'done' } | Refused> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/pause/end',
    { params: { path: { practice, request } }, body: { pressedBy, shownUntil: shown }, signal },
  );
  return response.status === 204 ? { result: 'done' } : refused(error, practice, pressedBy, signal);
}

async function refused(
  error: { code: string } | undefined,
  practice: string,
  pressedBy: string,
  signal: AbortSignal,
): Promise<Refused> {
  const known = REFUSALS.find((one) => one === error?.code);
  return known ? { result: known } : refusalOf(error, practice, pressedBy, signal);
}
