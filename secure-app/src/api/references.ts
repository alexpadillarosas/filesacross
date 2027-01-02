import { api } from './client';
import type { components } from './generated/visitor';

/** It says only what this visitor did, and never anything about the Reference. */
export type ReferenceRefusal =
  | { result: 'not-a-reference' }
  | { result: 'no-cookies' }
  /** The ID of the press belongs to another one, so it needs a new one. */
  | { result: 'no-press' }
  /** Nothing was sent or counted, because this address called too often. */
  | { result: 'too-busy' }
  | { result: 'not-a-code' }
  /** Or it doesn't work any more. */
  | { result: 'wrong'; triesLeft: number }
  /** This visitor pressed for a code, or typed wrong ones, too often. */
  | { result: 'limit' | 'blocked'; nextAt: string };
/** Only the ID of its link: the page of the link asks for everything else. */
interface Opened {
  result: 'opened';
  link: string;
}

const SEND = 20_000;

type Problem = Partial<components['schemas']['LinkProblem']>;

/** Rejects when the server didn't decide. */
function refusal(error: Problem | undefined): ReferenceRefusal {
  const nextAt = error?.nextAt ?? '';
  switch (error?.code) {
    case 'not-a-reference':
    case 'not-a-code':
      return { result: error.code };
    case 'bad-request':
      return { result: 'no-press' };
    case 'cookies-needed':
      return { result: 'no-cookies' };
    case 'too-many-calls':
      return { result: 'too-busy' };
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
 * Has a code sent, if the Reference is right. The answer never says whether it is.
 *
 * @param press the same one again after a lost answer, so that it sends no other code
 */
export async function askWithReference(
  reference: string,
  press: string,
): Promise<{ result: 'asked'; rememberDays: number } | Opened | ReferenceRefusal> {
  const { data, error } = await api.POST('/api/visitor/references/ask', {
    body: { reference, press },
    signal: AbortSignal.timeout(SEND),
  });
  if (data?.link) {
    return { result: 'opened', link: data.link.link };
  }
  return data?.rememberDays === undefined
    ? refusal(error)
    : { result: 'asked', rememberDays: data.rememberDays };
}

export async function enterReferenceCode(
  reference: string,
  code: string,
  remember: boolean,
): Promise<Opened | ReferenceRefusal> {
  const { data, error } = await api.POST('/api/visitor/references/enter', {
    body: { reference, code, remember },
    signal: AbortSignal.timeout(SEND),
  });
  return data?.link ? { result: 'opened', link: data.link } : refusal(error);
}
