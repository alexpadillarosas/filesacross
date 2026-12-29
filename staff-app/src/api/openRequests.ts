import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** One open Request, with only what the Map shows. */
export type OpenRequest = Schemas['RequestOnMap'];
/**
 * Stands for all open Requests, and is another one as soon as anything changed. Without a mark there
 * are too many of them.
 */
export type OpenMark = Schemas['OpenRequestsMark'];
export type OpenRequests = Schemas['OpenRequests'];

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

/** All of them at once. Rejects when the server didn't answer. */
export async function findOpenRequests(
  practice: string,
  /** Of whoever is signed in. */
  email: string,
  signal: AbortSignal,
): Promise<OpenRequests | Refused> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/requests/open', {
    params: { path: { practice } },
    signal,
  });
  return data?.requests ? data : refused(error, practice, email, signal);
}

/** Whether anything changed, without what it was. As above. */
export async function findOpenMark(
  practice: string,
  email: string,
  signal: AbortSignal,
): Promise<OpenMark | Refused> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/requests/open/mark', {
    params: { path: { practice } },
    signal,
  });
  return data?.askAgainSeconds ? data : refused(error, practice, email, signal);
}
