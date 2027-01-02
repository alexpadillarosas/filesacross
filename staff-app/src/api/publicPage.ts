import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** The public page of a practice, where its patients start. */
export type PublicPage = Schemas['PublicPage'];

/** Why a page wasn't switched on, off or given another address. */
const REFUSED = [
  'public-pages-closed',
  'public-page-changed',
  'practice-not-checked',
  'product-off',
  'practice-suspended',
  'address-opens-page',
] as const;
export type PublicPageRefusal = (typeof REFUSED)[number];

const WRONG = ['address-misshapen', 'address-not-free'] as const;
export interface WrongAddress {
  why: (typeof WRONG)[number];
  /** Free at this moment. Nothing when none was found. */
  proposal: string | undefined;
}

export type PublicPageResult =
  | { result: 'done'; now: PublicPage }
  | ({ result: 'wrong' } & WrongAddress)
  | { result: 'refused'; reason: PublicPageRefusal }
  /** Too many addresses were refused. Another one can be tried at that time. */
  | { result: 'limit'; nextAt: string }
  | { result: 'session-changed' };

interface Problem {
  code: string;
  proposal?: string | null;
  nextAt?: string | null;
}

/** @throws when the server didn't decide. It may have happened all the same. */
function result(page: PublicPage | undefined, error: Problem | undefined): PublicPageResult {
  if (page?.addresses) {
    return { result: 'done', now: page };
  }
  const why = WRONG.find((one) => one === error?.code);
  if (why) {
    return { result: 'wrong', why, proposal: error?.proposal ?? undefined };
  }
  if (error?.code === 'address-limit' && error.nextAt) {
    return { result: 'limit', nextAt: error.nextAt };
  }
  const reason = REFUSED.find((one) => one === error?.code);
  if (reason) {
    return { result: 'refused', reason };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  throw new Error('No useful answer');
}

const about = (practice: string) => ({
  params: { path: { practice } },
  signal: AbortSignal.timeout(20_000),
});

/** For its own Practice Admin, or whoever helps there. Rejects when the server didn't answer. */
export async function findPublicPage(
  practice: string,
  signal: AbortSignal,
): Promise<PublicPage | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/public-page', {
    params: { path: { practice } },
    signal,
  });
  if (data?.addresses) {
    return data;
  }
  // Its own practice is missing only when somebody else signed in meanwhile.
  if (error?.code === 'not-found' || sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** @param address only for the first time. Later it stays as it is */
export async function switchPageOn(
  practice: string,
  version: number,
  address: string | undefined,
): Promise<PublicPageResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/public-page/on', {
    ...about(practice),
    body: { version, ...(address !== undefined && { address }) },
  });
  return result(data, error);
}

export async function switchPageOff(practice: string, version: number): Promise<PublicPageResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/public-page/off', {
    ...about(practice),
    body: { version },
  });
  return result(data, error);
}

/** For the Super Admin. Rejects as above. */
export async function findPageOfPractice(
  practice: string,
  signal: AbortSignal,
): Promise<PublicPage | 'not-found' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/public-page/addresses', {
    params: { path: { practice } },
    signal,
  });
  if (data?.addresses) {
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

/** Another address for the same page, by the Super Admin. */
export async function addPageAddress(practice: string, address: string): Promise<PublicPageResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/public-page/addresses', {
    ...about(practice),
    body: { address },
  });
  return result(data, error);
}
