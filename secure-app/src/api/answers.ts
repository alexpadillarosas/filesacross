import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

/** What an Old Practice can answer when it doesn't send the Record. */
export type AnswerKind = components['schemas']['AnswerKind'];

export interface Answer {
  kind: AnswerKind;
  /** In the words of whoever answers. It can be empty. */
  reason: string;
  /** Made once for one answer, and the same whenever it is sent again. */
  press: string;
}

export type AnswerResult =
  /**
   * It was kept, now or since before. What counts now can be something else, or nothing, when the
   * practice let this one go on since then.
   */
  | { result: 'done'; answer: AnswerKind | undefined; answers: AnswerKind[] }
  /** The link isn't open in this browser any more. After some answers, a repeat gets this, too. */
  | { result: 'closed' }
  /** There is an answer already, perhaps the same one. */
  | { result: 'already'; kind: AnswerKind }
  /** Nobody can answer now. */
  | { result: 'changed' }
  | { result: 'too-long' };

const LONGEST_WAIT = 20_000;

/** Rejects when the server didn't decide, with {@link TooManyCalls} when it says so. */
export async function answerRequest(link: string, answer: Answer): Promise<AnswerResult> {
  const { data, error, response } = await api.POST('/api/visitor/links/{link}/answer', {
    params: { path: { link } },
    body: answer,
    signal: AbortSignal.timeout(LONGEST_WAIT),
  });
  if (data) {
    // The server sends null when nothing counts.
    return { result: 'done', answer: data.answer ?? undefined, answers: data.answers };
  }
  switch (error.code) {
    case 'not-signed-in':
      return { result: 'closed' };
    case 'already-answered':
      if ('kind' in error) {
        return { result: 'already', kind: error.kind };
      }
      throw new Error('No useful answer');
    case 'request-changed':
      return { result: 'changed' };
    case 'reason-too-long':
      return { result: 'too-long' };
    case 'too-many-calls':
      throw new TooManyCalls(response);
    default:
      throw new Error('No useful answer');
  }
}

/** Whether this answer did count, although nothing is open any more that could say it. */
export async function wasAnswered(link: string, press: string): Promise<boolean> {
  const { data } = await api.POST('/api/visitor/links/{link}/answered', {
    params: { path: { link } },
    body: { press },
    signal: AbortSignal.timeout(LONGEST_WAIT),
  });
  if (!data) {
    throw new Error('No useful answer');
  }
  return data.answered;
}
