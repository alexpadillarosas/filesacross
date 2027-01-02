import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** One practice, and everything that was ever stopped there, the newest first. */
export type PracticeStops = Schemas['PracticeStops'];
export type PracticeStop = Schemas['PracticeStop'];

/**
 * What the Super Admin does. The first two need a reason, and the newest one of the same kind that the
 * page showed, also when it was over. So a press that comes again never stops what went on meanwhile. The
 * others end what was seen.
 */
export type StopStep =
  | { kind: 'suspend' | 'stopNew'; reason: string; seen: string | undefined }
  | { kind: 'end'; stop: string; resetsDone: boolean }
  | { kind: 'allowNew'; stop: string };
export type StopKind = StopStep['kind'];

const WRONG = ['reason-missing', 'reason-too-long', 'resets-not-confirmed'] as const;
export type WrongStop = (typeof WRONG)[number];

export type StopResult =
  | { result: 'done'; now: PracticeStops }
  | { result: 'wrong'; why: WrongStop }
  /** The page showed an older one. Nothing was changed. */
  | { result: 'stop-changed' | 'not-found' | 'session-changed' };

/** Rejects when the server didn't answer. */
export async function findStops(
  practice: string,
  signal: AbortSignal,
): Promise<PracticeStops | 'not-found' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/stops', {
    params: { path: { practice } },
    signal,
  });
  if (data?.stops) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  throw new Error('No useful answer');
}

export type ArrivalCount = Schemas['ArrivalCount'];

/** How many Records arrived another way, for each route. Rejects when the server didn't answer. */
export async function findArrivals(
  practice: string,
  signal: AbortSignal,
): Promise<ArrivalCount[] | 'not-found' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/arrivals', {
    params: { path: { practice } },
    signal,
  });
  if (Array.isArray(data)) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  throw new Error('No useful answer');
}

function send(practice: string, step: StopStep) {
  const about = { params: { path: { practice } }, signal: AbortSignal.timeout(20_000) };
  switch (step.kind) {
    case 'suspend':
      return api.POST('/api/staff/practices/{practice}/suspend', {
        ...about,
        body: { reason: step.reason, ...(step.seen && { seen: step.seen }) },
      });
    case 'stopNew':
      return api.POST('/api/staff/practices/{practice}/stop-new-requests', {
        ...about,
        body: { reason: step.reason, ...(step.seen && { seen: step.seen }) },
      });
    case 'end':
      return api.POST('/api/staff/practices/{practice}/suspend/end', {
        ...about,
        body: { stop: step.stop, resetsDone: step.resetsDone },
      });
    case 'allowNew':
      return api.POST('/api/staff/practices/{practice}/stop-new-requests/end', {
        ...about,
        body: { stop: step.stop },
      });
  }
}

/** Rejects when the server didn't decide. It may have happened all the same. */
export async function changeStops(practice: string, step: StopStep): Promise<StopResult> {
  const { data, error } = await send(practice, step);
  if (data?.stops) {
    return { result: 'done', now: data };
  }
  const why = WRONG.find((one) => one === error?.code);
  if (why) {
    return { result: 'wrong', why };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  if (error?.code === 'stop-changed' || error?.code === 'not-found') {
    return { result: error.code };
  }
  throw new Error('No useful answer');
}
