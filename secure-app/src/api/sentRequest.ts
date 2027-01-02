import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** A Request that is open, with the Patient. It is only ever kept in memory. */
export type SentRequest = Schemas['LinkedRequest'];
/** The copy of the Signed Form for this Old Practice. */
export type SentForm = Schemas['SentForm'];

/** A form that somebody signed on paper. Another call gives its scan. */
export type SentPaperForm = Schemas['SentPaperForm'];

/** The server reads the form each time, and that can take a while. */
const READ = 30_000;
/** For a whole scan on a slow line. The server gives it up before that. */
const WHOLE_SCAN = 7 * 60_000;

/**
 * What was sent, or "closed" when the link isn't open in this browser any more. Rejects when the
 * server didn't decide, with {@link TooManyCalls} when it says so.
 */
export async function seeSentRequest(link: string): Promise<SentRequest | 'closed'> {
  const { data, error, response } = await api.POST('/api/visitor/links/{link}/request', {
    params: { path: { link } },
    signal: AbortSignal.timeout(READ),
  });
  if (data?.reference !== undefined) {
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

export type CopyResult =
  | { result: 'done'; content: Blob }
  | { result: 'closed' }
  /** The form can't be shown any more, whatever the reason. */
  | { result: 'changed' }
  /** It was downloaded too often. */
  | { result: 'limit'; nextAt: string };

/**
 * The copy of the Signed Form as a PDF. The History has it before it arrives. Rejects when the server
 * didn't answer, with {@link TooManyCalls} when it says so.
 */
export async function downloadSignedForm(link: string): Promise<CopyResult> {
  return resultOf(
    await api.POST('/api/visitor/links/{link}/signed-form', {
      params: { path: { link } },
      parseAs: 'blob',
      signal: AbortSignal.timeout(READ),
    }),
  );
}

/** The scan of a form that somebody signed on paper, as it was confirmed. Otherwise as above. */
export async function openPaperForm(link: string): Promise<CopyResult> {
  return resultOf(
    await api.POST('/api/visitor/links/{link}/paper-form', {
      params: { path: { link } },
      parseAs: 'blob',
      signal: AbortSignal.timeout(WHOLE_SCAN),
    }),
  );
}

function resultOf({
  data,
  error,
  response,
}: {
  data?: Blob;
  error?: { code: string } | Schemas['LinkProblem'];
  response: Response;
}): CopyResult {
  if (data) {
    return { result: 'done', content: data };
  }
  switch (error?.code) {
    case 'not-signed-in':
      return { result: 'closed' };
    case 'signed-form-changed':
      return { result: 'changed' };
    case 'copy-limit':
      if ('nextAt' in error && error.nextAt && !Number.isNaN(Date.parse(error.nextAt))) {
        return { result: 'limit', nextAt: error.nextAt };
      }
      throw new Error('No useful answer');
    case 'too-many-calls':
      throw new TooManyCalls(response);
    default:
      throw new Error('No useful answer');
  }
}
