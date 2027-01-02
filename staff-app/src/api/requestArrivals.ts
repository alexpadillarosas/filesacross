import { api } from './client';
import type { components } from './generated/staff';
import { askedFilesOf } from './moreFiles';
import { refusalOf, type OpenedRequest } from './requests';

/** How a Record arrived without us. */
export type Route = components['schemas']['RequestArrival']['route'];

/** In the order of the list. */
export const ROUTES: readonly Route[] = ['USB', 'PAPER', 'SECURE_MESSAGING', 'OTHER'];

/** Nothing was changed. */
const REFUSALS = [
  'request-changed',
  'request-received',
  'files-held',
  'temporarily-unavailable',
] as const;

export type ArrivalResult =
  'done' | (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' | 'session-changed';

/**
 * Completes the Request, which nobody can undo. Repeated, it counts once. Rejects when the server didn't
 * decide. It may have been recorded all the same.
 */
export async function recordArrival(
  practice: string,
  /** As the page showed it, so that nobody confirms what they haven't read. */
  about: OpenedRequest,
  /** Of whoever pressed. */
  pressedBy: string,
  route: Route,
): Promise<ArrivalResult> {
  const { id, status, since, arriving } = about;
  if (!status || !arriving) {
    return 'request-changed';
  }
  const asked = askedFilesOf(about)[0]?.id;
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/arrived',
    {
      params: { path: { practice, request: id } },
      body: { route, status, since, telling: arriving.telling, pressedBy, ...(asked && { asked }) },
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
