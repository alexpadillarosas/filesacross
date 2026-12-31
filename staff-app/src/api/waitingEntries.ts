import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** An entry that looks like an earlier one, with the practice that added it. */
export type WaitingEntry = Schemas['WaitingEntry'];
export type WaitingEntries = Schemas['WaitingEntries'];
/** Another entry, compared with one that waits. */
export type LookAlike = Schemas['LookAlike'];
/** One that waits, or how it was decided. */
export type OpenedEntry = Schemas['OpenedWaitingEntry'];
export type FoundLookAlikes = Schemas['FoundLookAlikes'];
export type EntryDecision = Schemas['EntryDecision'];

/** Nothing is there, or somebody else signed in meanwhile. */
function noAnswer(error: { code: string } | undefined): 'session-changed' | 'not-found' {
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'not-found') {
    return error.code;
  }
  throw new Error('No useful answer');
}

/** The oldest first, or what came after one. Rejects when the server didn't answer, as all here. */
export async function findWaitingEntries(after: string | undefined, signal: AbortSignal) {
  const { data, error } = await api.GET('/api/staff/directory/waiting', {
    params: { query: after === undefined ? {} : { after } },
    signal,
  });
  return data?.entries ? data : noAnswer(error);
}

export async function openWaitingEntry(entry: string, signal: AbortSignal) {
  const { data, error } = await api.GET('/api/staff/directory/waiting/{entry}', {
    params: { path: { entry } },
    signal,
  });
  return data?.similar ? data : noAnswer(error);
}

/** What is typed travels in the body, never in the address. */
export async function searchLookAlikes(entry: string, text: string, signal: AbortSignal) {
  const { data, error } = await api.POST('/api/staff/directory/waiting/{entry}/search', {
    params: { path: { entry } },
    body: { text },
    signal,
  });
  return data?.entries ? data : noAnswer(error);
}

export type DecisionResult =
  | { result: 'done' }
  /** Nothing was saved. Not all of these were shown before. */
  | { result: 'entry-similar'; similar: LookAlike[]; more: boolean }
  /** Nothing was saved. */
  | {
      result:
        | 'entry-decided'
        | 'entry-waits'
        | 'entry-gone'
        | 'entry-in-use'
        | 'temporarily-unavailable'
        | 'not-found'
        | 'session-changed';
    };

const REFUSALS = [
  'entry-decided',
  'entry-waits',
  'entry-gone',
  'entry-in-use',
  'temporarily-unavailable',
] as const;

export interface Decision {
  decision: EntryDecision;
  /** Only for SAME: the entry that stays. The person says that both are one place. */
  staying?: string;
  /** The IDs of all that the person has seen beside it. */
  shown: string[];
}

/** It may be decided all the same when this rejects. */
export async function decideWaitingEntry(
  entry: string,
  /** Of whoever pressed. */
  pressedBy: string,
  { decision, staying, shown }: Decision,
): Promise<DecisionResult> {
  const { response, error } = await api.POST('/api/staff/directory/waiting/{entry}/decision', {
    params: { path: { entry } },
    body: { pressedBy, decision, shown, ...(staying && { staying, onePlace: true }) },
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status === 204) {
    return { result: 'done' };
  }
  if (error && 'similar' in error && error.code === 'entry-similar') {
    return { result: error.code, similar: error.similar, more: error.more };
  }
  const known = REFUSALS.find((one) => one === error?.code);
  return { result: known ?? noAnswer(error) };
}
