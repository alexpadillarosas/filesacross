import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';

type Schemas = components['schemas'];

/**
 * What the page showed when somebody confirmed. By the IDs, because the server compares them. Also
 * whether it warned that what is being checked is deleted with it.
 */
export type ShownFiles = Pick<
  Schemas['RightPatientRequest'],
  'newest' | 'files' | 'blocked' | 'endsAdditions'
>;

/** Nothing was confirmed or deleted. */
const REFUSALS = [
  'files-not-downloaded',
  'files-changed',
  'additions-running',
  'request-changed',
  'temporarily-unavailable',
] as const;

export type RightPatientResult =
  'done' | (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' | 'session-changed';

/**
 * Somebody confirms that every file is the Patient's, and then every copy is deleted for good. Rejects
 * when the server didn't decide, and then nobody knows: it can have been confirmed all the same.
 */
export async function confirmRightPatient(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  shown: ShownFiles,
): Promise<RightPatientResult> {
  // The server gives up before this: see LONGEST in RightPatient.java.
  const signal = AbortSignal.timeout(30_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/right-patient',
    {
      params: { path: { practice, request } },
      body: { ...shown, pressedBy, confirmed: true },
      signal,
    },
  );
  if (response.status === 204) {
    return 'done';
  }
  const known = REFUSALS.find((one) => one === error?.code);
  if (known) {
    return known;
  }
  const { result } = await refusalOf(error, practice, pressedBy, signal);
  if (result === 'limit') {
    throw new Error('No useful answer');
  }
  return result;
}
