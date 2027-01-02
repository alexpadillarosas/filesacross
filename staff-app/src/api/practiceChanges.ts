import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

export type PracticeChange = components['schemas']['PracticeChange'];
/** Those of the details, or those of the accounts. */
export type ChangesOf = 'details' | 'people';

export interface PracticeChanges {
  /** The newest first. */
  changes: PracticeChange[];
  /** Whether there are older ones, which the server keeps. */
  more: boolean;
}

/** Rejects when the server didn't answer. */
export async function findChanges(
  practice: string,
  of: ChangesOf,
  signal: AbortSignal,
): Promise<PracticeChanges | 'session-changed'> {
  const request = { params: { path: { practice } }, signal };
  const { data, error } =
    of === 'details'
      ? await api.GET('/api/staff/practices/{practice}/details/history', request)
      : await api.GET('/api/staff/practices/{practice}/team/history', request);
  if (data?.changes) {
    return data;
  }
  // Its own practice is missing only when somebody else signed in meanwhile.
  if (error?.code === 'not-found' || sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
