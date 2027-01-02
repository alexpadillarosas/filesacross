import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/** One open Request, with only what the Map shows. */
export type OpenRequest = Schemas['RequestOnMap'];

/** Between the form on which a patient wrote an Old Practice and its ID there. */
const ON_FORM = '_';

/**
 * What stands for one Old Practice on the Map and in its address: its entry, or the form and the ID
 * on it, because the browser of a patient made that ID, so two forms can have the same.
 */
export const keyOf = ({ id, typedIn }: Pick<OpenRequest['oldPractice'], 'id' | 'typedIn'>) =>
  typedIn ? `${typedIn}${ON_FORM}${id}` : id;

/** Whether it is only on a form, so that the Directory knows nothing of it. */
export const isOnForm = (key: string) => key.includes(ON_FORM);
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
