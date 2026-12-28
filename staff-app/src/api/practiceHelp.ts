import type { components } from './generated/staff';
import { api } from './client';
import { helpEntry } from './helpEntry';
import { sessionChanged } from './sessionChanged';

export type PracticeVisit = components['schemas']['PracticeVisit'];

/** The ID of the new entry. Rejects when the server didn't answer. Trying again begins another one. */
export async function startHelping(
  practice: string,
): Promise<{ entry: string } | 'not-found' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/help', {
    params: { path: { practice } },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.entry) {
    return data;
  }
  if (error?.code === 'not-found') {
    return error.code;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/**
 * Rejects unless the entry has really ended on the server.
 *
 * @param entry only for one that this tab never used
 */
export async function stopHelping(entry?: string): Promise<void> {
  const { error, response } = await api.DELETE('/api/staff/practice-help', {
    ...(entry && { headers: { 'FilesAcross-Help': entry } }),
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status !== 204 && response.status !== 401 && error?.code !== 'help-ended') {
    throw new Error('No useful answer');
  }
}

/** Somebody did something here. When this fails, the next question about the session tells why. */
export async function goOnHelping(): Promise<void> {
  if (helpEntry()) {
    await api
      .POST('/api/staff/practice-help/active', { signal: AbortSignal.timeout(20_000) })
      .catch(() => undefined);
  }
}

/** The newest first. Rejects when the server didn't answer. */
export async function findVisits(
  signal: AbortSignal,
): Promise<{ visits: PracticeVisit[]; more: boolean } | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practice-help/history', { signal });
  if (data?.visits) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
