import { TooManyCalls } from './calls';
import { api } from './client';
import type { TypedSigner } from './forms';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** What everybody may know about an Old Practice. */
export type PublicOldPractice = Schemas['PublicOldPractice'];
/** Those that fit best, and whether there are more. */
export type FoundPractices = Schemas['PublicSearch'];
/** The form with what was typed, word for word. */
export type PublicForm = Schemas['PublicForm'];
/** What must be corrected: where, and what is the matter with it. */
export type WrongInForm = Schemas['WrongInPublicForm'];
export type WrongField = WrongInForm['field'];

/** An Old Practice that was chosen in the list, or typed. Then it has no state. */
export interface NamedPractice {
  name: string;
  suburb: string;
  state?: PublicOldPractice['state'];
}

/** Everything as it was typed. */
export interface TypedForm {
  /** Made up by the page. */
  form: string;
  name: string;
  dateOfBirth: string;
  previousName: string;
  email: string;
  phone: string;
  /** Never both. */
  helper?: string;
  signer?: TypedSigner;
  oldPractices: NamedPractice[];
}

const SEARCH = 10_000;
const CHECK = 20_000;

/**
 * @returns "limit" after too many searches within an hour
 * @throws when the server didn't decide
 */
export async function searchOldPractices(
  page: string,
  text: string,
  stop: AbortSignal,
): Promise<FoundPractices | 'limit' | 'not-available'> {
  const { data, error, response } = await api.POST('/api/visitor/public-pages/{page}/search', {
    params: { path: { page } },
    body: { text },
    signal: AbortSignal.any([stop, AbortSignal.timeout(SEARCH)]),
  });
  if (data) {
    return data;
  }
  switch (error.code) {
    case 'page-search-limit':
      return 'limit';
    case 'page-not-available':
      return 'not-available';
    default:
      throw noAnswer(response);
  }
}

const noAnswer = (response: Response) =>
  response.status === 429 ? new TooManyCalls(response) : new Error('No useful answer');

/**
 * What the form says with this, or everything that is wrong with it. The server keeps nothing.
 * @throws when the server didn't decide
 */
export async function checkPublicForm(
  page: string,
  typed: TypedForm,
): Promise<{ ready: PublicForm } | { wrong: readonly WrongInForm[] } | 'not-available'> {
  const { data, error, response } = await api.POST('/api/visitor/public-pages/{page}/form', {
    params: { path: { page } },
    body: typed,
    signal: AbortSignal.timeout(CHECK),
  });
  if (data) {
    return { ready: data };
  }
  if ('wrong' in error) {
    // A place that there isn't comes as nothing.
    const wrong = error.wrong.map(({ field, fault, place }) => ({
      ...{ field, fault },
      ...(typeof place === 'number' && { place }),
    }));
    return { wrong };
  }
  if (error.code === 'page-not-available') {
    return 'not-available';
  }
  throw noAnswer(response);
}
