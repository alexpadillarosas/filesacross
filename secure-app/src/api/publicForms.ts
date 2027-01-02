import { TooManyCalls } from './calls';
import { api } from './client';
import type { Signature, TypedSigner, WrongSignature } from './forms';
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
const SIGN = 30_000;

/** For how long a code works, and how many of them one address can get. */
export type AskedCode = Schemas['PageCodeAsked'];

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
    return { wrong: withoutNothing(error.wrong) };
  }
  if (error.code === 'page-not-available') {
    return 'not-available';
  }
  throw noAnswer(response);
}

/** A place that there isn't comes as nothing. */
const withoutNothing = (wrong: readonly WrongInForm[]): WrongInForm[] =>
  wrong.map(({ field, fault, place }) => ({
    ...{ field, fault },
    ...(typeof place === 'number' && { place }),
  }));

/**
 * It never says whether the address exists, or whether it got as many codes as it can.
 * @returns "limit" after too many codes within an hour
 * @throws when nobody knows whether one was sent
 */
export async function askForPageCode(
  page: string,
  form: string,
  email: string,
): Promise<AskedCode | 'limit' | 'wrong-address' | 'not-available'> {
  const { data, error, response } = await api.POST('/api/visitor/public-pages/{page}/codes', {
    params: { path: { page } },
    body: { form, email },
    signal: AbortSignal.timeout(CHECK),
  });
  if (data) {
    return data;
  }
  switch (error.code) {
    case 'page-codes-limit':
      return 'limit';
    case 'email-wrong':
      return 'wrong-address';
    case 'page-not-available':
      return 'not-available';
    default:
      throw noAnswer(response);
  }
}

/**
 * @returns for how many minutes no code is taken any more, after too many wrong ones
 * @throws when nobody knows whether it was right
 */
export async function enterPageCode(
  page: string,
  form: string,
  email: string,
  code: string,
): Promise<'right' | 'wrong' | { blocked: number } | 'not-available'> {
  const { error, response } = await api.POST('/api/visitor/public-pages/{page}/codes/enter', {
    params: { path: { page } },
    body: { form, email, code },
    signal: AbortSignal.timeout(CHECK),
  });
  if (!error) {
    return 'right';
  }
  switch (error.code) {
    case 'page-code-blocked':
      if ('minutes' in error) {
        return { blocked: error.minutes };
      }
      break;
    case 'wrong-code':
      return 'wrong';
    case 'page-not-available':
      return 'not-available';
  }
  throw noAnswer(response);
}

export type SignedPublicForm =
  | 'signed'
  /** It was signed before, and said something else then. */
  | 'signed-before'
  | 'code-needed'
  | 'too-many-tries'
  | 'not-available'
  /** What the form says now. It must be read again. */
  | { changed: PublicForm }
  | { wrong: readonly WrongInForm[] }
  | { missing: readonly WrongSignature[] };

/**
 * Only after "Is this right?" was answered with yes. It can be sent again, and is signed once.
 * @param fingerprint of the form that was read
 * @throws when nobody knows whether it was signed
 */
export async function signPublicForm(
  page: string,
  typed: TypedForm,
  fingerprint: string,
  signature: Signature,
): Promise<SignedPublicForm> {
  const { error, response } = await api.POST('/api/visitor/public-pages/{page}/signature', {
    params: { path: { page } },
    body: { details: typed, fingerprint, confirmed: true, ...signature },
    signal: AbortSignal.timeout(SIGN),
  });
  if (!error) {
    return 'signed';
  }
  // What an answer doesn't have can be there as nothing, so only the code says which one it is.
  switch (error.code) {
    case 'signature-wrong':
      if ('wrong' in error) {
        return { missing: error.wrong as WrongSignature[] };
      }
      break;
    case 'public-form-wrong':
      if ('wrong' in error) {
        return { wrong: withoutNothing(error.wrong as WrongInForm[]) };
      }
      break;
    case 'public-form-changed':
      if ('form' in error) {
        return { changed: error.form };
      }
      break;
    case 'public-form-signed-before':
      return 'signed-before';
    case 'page-code-needed':
      return 'code-needed';
    case 'too-many-tries':
      return error.code;
    case 'page-not-available':
      return 'not-available';
  }
  throw noAnswer(response);
}
