import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** What an Upload Link shows. It says nothing about the Patient. */
export type ShownLink = Schemas['ShownLink'];
/** Until the link closes in this browser. */
export type LinkTime = Schemas['LinkTime'];

/** Why nothing was opened or sent. */
export type LinkRefusal =
  /** No link that the server knows, or nothing that this browser has open. */
  | { result: 'refused' }
  /** It works no longer, or not now. Opening it again says why. */
  | { result: 'changed' }
  | { result: 'no-cookies' }
  /** Nothing was sent or counted, because this address called too often. */
  | { result: 'too-busy' }
  | { result: 'not-a-code' }
  | { result: 'too-old' }
  | { result: 'wrong'; triesLeft: number }
  /** Too many codes were sent, or too many wrong ones typed. */
  | { result: 'limit' | 'blocked'; nextAt: string };
export type LinkResult = { result: 'shown'; link: ShownLink } | LinkRefusal;

const LOOK = 4000;
const SEND = 20_000;

interface Problem {
  code: string;
  triesLeft?: number | null;
  nextAt?: string | null;
}

/** Rejects when the server didn't decide. */
function result(link: ShownLink | undefined, error: Problem | undefined): LinkResult {
  if (link?.state) {
    return { result: 'shown', link };
  }
  const nextAt = error?.nextAt ?? '';
  switch (error?.code) {
    // The last two never come from our own link, but somebody can type anything after "#".
    case 'link-refused':
    case 'bad-request':
    case 'not-found':
      return { result: 'refused' };
    case 'link-changed':
      return { result: 'changed' };
    case 'too-many-calls':
      return { result: 'too-busy' };
    case 'cookies-needed':
      return { result: 'no-cookies' };
    case 'not-a-code':
      return { result: 'not-a-code' };
    case 'code-too-old':
      return { result: 'too-old' };
    case 'wrong-code':
      return { result: 'wrong', triesLeft: error.triesLeft ?? 0 };
    case 'code-limit':
      return { result: 'limit', nextAt };
    case 'too-many-tries':
      return { result: 'blocked', nextAt };
    default:
      throw new Error('No useful answer');
  }
}

/**
 * Shows who asks, and sends nothing.
 *
 * @param reopen whether a browser that is remembered has it open then
 */
export async function openLink(token: string, reopen: boolean): Promise<LinkResult> {
  const { data, error } = await api.POST('/api/visitor/links/open', {
    body: { token, reopen },
    signal: AbortSignal.timeout(SEND),
  });
  return result(data, error);
}

/** The same without the token, only where the link is open or remembered. */
export async function resumeLink(link: string, reopen: boolean): Promise<LinkResult> {
  const { data, error } = await api.POST('/api/visitor/links/{link}/resume', {
    params: { path: { link } },
    body: { reopen },
    signal: AbortSignal.timeout(SEND),
  });
  return result(data, error);
}

/**
 * Sends a code by email.
 *
 * @param codesSent as the page shows it. Sent again after a lost answer, it sends no other code
 */
export async function sendLinkCode(
  link: string,
  token: string,
  codesSent: number,
): Promise<LinkResult> {
  const { data, error } = await api.POST('/api/visitor/links/{link}/code', {
    params: { path: { link } },
    body: { token, codesSent },
    signal: AbortSignal.timeout(SEND),
  });
  return result(data, error);
}

export async function enterLinkCode(
  link: string,
  token: string,
  code: string,
  remember: boolean,
): Promise<LinkResult> {
  const { data, error } = await api.POST('/api/visitor/links/{link}/enter', {
    params: { path: { link } },
    body: { token, code, remember },
    signal: AbortSignal.timeout(SEND),
  });
  return result(data, error);
}

/**
 * How much time is left, or "closed" when the link isn't open in this browser any more. Rejects when
 * the server didn't decide, with {@link TooManyCalls} when it says so.
 *
 * @param isActivity whether somebody did something since the last time
 */
export async function lookAtLink(
  link: string,
  isActivity: boolean,
  signal: AbortSignal,
): Promise<LinkTime | 'closed'> {
  const options = {
    params: { path: { link } },
    signal: AbortSignal.any([signal, AbortSignal.timeout(LOOK)]),
  };
  const { data, error, response } = isActivity
    ? await api.POST('/api/visitor/links/{link}/active', options)
    : await api.GET('/api/visitor/links/{link}', options);
  if (data?.secondsLeft !== undefined) {
    return data;
  }
  if (error?.code === 'not-signed-in') {
    return 'closed';
  }
  if (error?.code === 'too-many-calls') {
    throw new TooManyCalls(response);
  }
  throw new Error('No useful answer');
}

/** Closes this one in this browser. Rejects when that isn't sure. */
export async function leaveLink(link: string): Promise<void> {
  const { response } = await api.POST('/api/visitor/links/{link}/leave', {
    params: { path: { link } },
    signal: AbortSignal.timeout(SEND),
  });
  if (response.status !== 204) {
    throw new Error('No useful answer');
  }
}
