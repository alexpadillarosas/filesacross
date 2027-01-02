import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenedRequest } from './requests';

type Schemas = components['schemas'];

/** What to know before ending a Request. */
export type RequestStop = Schemas['RequestStop'];
/** Of the short list. */
export type CloseChoice = NonNullable<OpenedRequest['closedChoice']>;
/** What is wrong with the reason. */
export type WrongClosing = Schemas['ClosingProblem']['why'];

/** The Patient changed their mind, or the practice has a reason. */
export type Ending =
  { kind: 'withdraw' } | { kind: 'close'; choice: CloseChoice | ''; note: string };

/** Nothing was changed. */
const REFUSALS = [
  'request-changed',
  'request-ended',
  'request-received',
  'temporarily-unavailable',
] as const;

export type StopResult =
  | { result: 'done' }
  | { result: 'wrong'; why: WrongClosing }
  | { result: (typeof REFUSALS)[number] | 'not-found' | 'practice-suspended' }
  | { result: 'session-changed' };

export type ReopenResult =
  | 'done'
  | 'request-changed'
  | 'cannot-reopen'
  | 'product-off'
  | 'temporarily-unavailable'
  | 'not-found'
  | 'practice-suspended'
  | 'session-changed';

/** Nothing is sent by it. Repeated, it counts once. Rejects when the server didn't decide. */
export async function reopenRequest(
  practice: string,
  request: string,
  pressedBy: string,
  /** When it closed, as the page showed it, so that nobody passes over a later end. */
  since: string,
): Promise<ReopenResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/reopen',
    { params: { path: { practice, request } }, body: { pressedBy, since }, signal },
  );
  if (response.status === 204) {
    return 'done';
  }
  switch (error?.code) {
    case 'request-changed':
    case 'cannot-reopen':
    case 'product-off':
    case 'temporarily-unavailable':
      return error.code;
  }
  const { result } = await refusalOf(error, practice, pressedBy, signal);
  if (result === 'limit') {
    throw new Error('No useful answer');
  }
  return result;
}

/** As the page showed it. */
interface ShownBefore {
  status: NonNullable<OpenedRequest['status']>;
  /** When it got that status, so that an old page doesn't undo what somebody did since. */
  since: string;
  /** What the page said about telling the Old Practice. */
  telling: RequestStop['telling'];
}

/** Rejects when the server didn't decide. It may have ended all the same. */
export async function endRequest(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  shown: ShownBefore,
  ending: Ending,
): Promise<StopResult> {
  const { status, since, telling } = shown;
  const signal = AbortSignal.timeout(20_000);
  const params = { path: { practice, request } };
  const { response, error } =
    ending.kind === 'withdraw'
      ? await api.POST('/api/staff/practices/{practice}/requests/{request}/withdraw', {
          params,
          body: { status, since, telling, pressedBy },
          signal,
        })
      : await api.POST('/api/staff/practices/{practice}/requests/{request}/close', {
          params,
          body: {
            status,
            since,
            telling,
            pressedBy,
            ...(ending.choice && { choice: ending.choice }),
            // Words that belong to no other reason never leave the page.
            ...(ending.choice === 'OTHER' && { note: ending.note }),
          },
          signal,
        });
  if (response.status === 204) {
    return { result: 'done' };
  }
  if (error?.code === 'closing-wrong') {
    return { result: 'wrong', why: (error as Schemas['ClosingProblem']).why };
  }
  const known = REFUSALS.find((one) => one === error?.code);
  if (known) {
    return { result: known };
  }
  const refused = await refusalOf(error, practice, pressedBy, signal);
  if (refused.result === 'limit') {
    throw new Error('No useful answer');
  }
  return refused;
}
