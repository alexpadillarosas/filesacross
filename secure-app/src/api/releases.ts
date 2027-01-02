import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/**
 * Whether the practice has what was sent, the IDs of those files, and why each other one is missing.
 * Never their names.
 */
export type Released = Schemas['Released'];

const LONGEST_WAIT = 20_000;

/**
 * Asked once a link doesn't work any more, because that is how a release ends. Rejects when the
 * server didn't decide, with {@link TooManyCalls} when it says so.
 */
export async function wereFilesReleased(link: string): Promise<Released> {
  const { data, response } = await api.POST('/api/visitor/links/{link}/released', {
    params: { path: { link } },
    signal: AbortSignal.timeout(LONGEST_WAIT),
  });
  if (data?.released !== undefined) {
    return data;
  }
  if (response.status === 429) {
    throw new TooManyCalls(response);
  }
  throw new Error('No useful answer');
}

/**
 * Keeps that somebody wants to hear of FilesAcross, at the address of the Request. Nothing is sent
 * for it yet. Rejects when nobody knows whether it is kept.
 *
 * @returns false when it can't be kept any more, and trying again wouldn't help
 */
export async function wantToHear(link: string): Promise<boolean> {
  const { response } = await api.POST('/api/visitor/links/{link}/invitation', {
    params: { path: { link } },
    // Which words the page shows. Other words get another name here and in the server.
    body: { answer: 'YES', wording: 'FIRST' },
    signal: AbortSignal.timeout(LONGEST_WAIT),
  });
  if (!response.ok && response.status !== 404) {
    throw new Error('No useful answer');
  }
  return response.ok;
}
