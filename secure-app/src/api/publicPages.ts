import { api } from './client';
import type { components } from './generated/visitor';

/** What the public page of a practice shows. It says nothing about any patient. */
export type OpenPage = components['schemas']['OpenPage'];

const TIME = 20_000;

/** @throws when the server didn't decide. */
function result(page: OpenPage | undefined, error: { code: string } | undefined) {
  if (page?.page) {
    return page;
  }
  if (error?.code === 'page-not-available') {
    return 'not-available';
  }
  throw new Error('No useful answer');
}

/** @param address what stands after "/p/", as it was typed. The server never says why it opens nothing */
export async function openPublicPage(address: string): Promise<OpenPage | 'not-available'> {
  const { data, error } = await api.POST('/api/visitor/public-pages/open', {
    body: { address },
    signal: AbortSignal.timeout(TIME),
  });
  return result(data, error);
}

/** Somebody is there, so its time begins again. "Not available" also when its time was over. */
export async function stayOnPublicPage(page: string): Promise<OpenPage | 'not-available'> {
  const { data, error } = await api.POST('/api/visitor/public-pages/{page}/continue', {
    params: { path: { page } },
    signal: AbortSignal.timeout(TIME),
  });
  return result(data, error);
}
