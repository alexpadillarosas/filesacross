import type { Middleware } from 'openapi-fetch';
import type { RequestEndpoint } from './requestActions';

/** One Request that somebody opened, for as long as it is open. */
export interface Opened {
  request: string;
  /** Once they are known. */
  pack?: string;
  reference?: string;
  isThere: boolean;
}

/** They only ask. When nobody sees that one of them failed, nothing is lost. */
const QUESTIONS: ReadonlySet<string> = new Set<RequestEndpoint>([
  'POST requests/{request}/open',
  'POST requests/{request}/history',
  'POST requests/{request}/notes/earlier',
  'POST requests/{request}/paper-form/look',
  'POST signing-packs/{pack}/open',
]);
const PRACTICE = '/api/staff/practices/{practice}/';

const opened = new Set<Opened>();
const listeners = new Set<(one: Opened) => void>();
/** Actions without an answer, by the ID of the call. */
const waiting = new Map<string, Opened>();

/** Whatever is changed in what this gives counts at once. */
export function openedNow(request: string): Opened {
  const one = { request, isThere: true };
  opened.add(one);
  return one;
}

export function notOpenedNow(one: Opened): void {
  one.isThere = false;
  opened.delete(one);
}

/**
 * Tells about each action that failed after what somebody pressed was closed, so that nobody has seen
 * it.
 *
 * @returns ends it
 */
export function onUnseenFailure(tell: (one: Opened) => void): () => void {
  listeners.add(tell);
  return () => {
    listeners.delete(tell);
  };
}

function ended(call: string, hasFailed: boolean): void {
  const one = waiting.get(call);
  waiting.delete(call);
  if (one && hasFailed && !one.isThere) {
    for (const tell of listeners) {
      tell(one);
    }
  }
}

/** Sees every call, so no action has to do anything for it. */
export const watchActions: Middleware = {
  onRequest({ id, request, schemaPath, params }) {
    const endpoint = `${request.method} ${schemaPath.replace(PRACTICE, '')}`;
    if (request.method === 'GET' || QUESTIONS.has(endpoint)) {
      return;
    }
    const { request: ofRequest, pack } = params.path ?? {};
    const one = [...opened].find(
      (now) =>
        (ofRequest !== undefined && now.request === ofRequest) ||
        (pack !== undefined && now.pack === pack),
    );
    if (one) {
      waiting.set(id, one);
    }
  },
  onResponse({ id, response }) {
    ended(id, !response.ok);
  },
  onError({ id, error }) {
    // Then the app itself gave it up.
    ended(id, !(error instanceof DOMException && error.name === 'AbortError'));
  },
};
