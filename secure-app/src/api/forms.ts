import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** What the form says about the Patient, the practice and each Old Practice. */
export type SignerForm = Schemas['SignerForm'];
/** What is missing before the form can be signed. */
export type WrongSignature = Schemas['WrongSignature'];
/** Drawn in a field of a fixed size, or a typed name with a tick. */
export type Signature =
  | { method: 'DRAWN'; strokes: number[][] }
  | { method: 'TYPED'; typedName: string; ticked: boolean };
/** The practice's tablet or the own phone, as Staff chose it with the code. */
export type SigningDevice = Schemas['SigningDevice'];
/** What the Patient can say is wrong. */
export type FormProblem = Schemas['ReturnedFormRequest']['problem'];

/** The time that is left, and the details once the right date of birth was given. */
export interface OpenForm {
  result: 'open';
  secondsLeft: number;
  secondsUntilWarning: number;
  /** Whether it stays open for longer when somebody does something. */
  canStay: boolean;
  says?: SignerForm | undefined;
}

/** Whatever the reason is, this browser has nothing open any more. */
export type Over =
  /** Unknown is a browser without a session: it ended, or the browser never kept it. */
  { result: 'closed'; isUnknown: boolean } | { result: 'stopped' };

const LOOK = 4000;
const SEND = 20_000;
/** The server first stores a file, which can be slow. */
const SIGN = 30_000;

/** Rejects when the server didn't decide. */
function overOr(error: { code: string } | undefined): Over {
  switch (error?.code) {
    case 'not-signed-in':
      return { result: 'closed', isUnknown: true };
    // This browser opened another one since then, also of the same form.
    case 'not-found':
      return { result: 'closed', isUnknown: false };
    case 'not-possible-now':
    case 'practice-suspended':
    case 'practice-not-checked':
      return { result: 'stopped' };
    default:
      throw new Error('No useful answer');
  }
}

const open = (now: Schemas['FormNow']): OpenForm => ({ result: 'open', ...now });

/** Uses the code up. Rejects when the server didn't answer, and then perhaps it is used up too. */
export async function openForm(
  code: string,
): Promise<
  { result: 'opened'; form: string; device: SigningDevice; now: OpenForm } | { result: 'refused' }
> {
  const { data, error } = await api.POST('/api/visitor/forms/open', {
    body: { code },
    signal: AbortSignal.timeout(SEND),
  });
  if (data?.form) {
    const { form, device, ...now } = data;
    return { result: 'opened', form, device, now: open(now) };
  }
  if (error?.code === 'link-refused' || error?.code === 'bad-request') {
    return { result: 'refused' };
  }
  throw new Error('No useful answer');
}

/**
 * Closes the form that this page had open, and never a newer one of another page. A page that knows
 * of none closes whatever this browser still has open. Rejects when that isn't sure.
 */
export async function leaveForm(form: string | undefined): Promise<void> {
  const { response } = await api.POST('/api/visitor/forms/leave', {
    body: form === undefined ? {} : { form },
    signal: AbortSignal.timeout(SEND),
  });
  if (response.status !== 204) {
    throw new Error('No useful answer');
  }
}

/**
 * What the form says now.
 *
 * @param isActivity whether somebody did something, so that the time begins again
 */
export async function lookAtForm(
  form: string,
  isActivity: boolean,
  signal: AbortSignal,
): Promise<OpenForm | Over> {
  const request = {
    params: { path: { form } },
    signal: AbortSignal.any([signal, AbortSignal.timeout(LOOK)]),
  };
  const { data, error } = isActivity
    ? await api.POST('/api/visitor/forms/{form}/active', request)
    : await api.GET('/api/visitor/forms/{form}', request);
  return data?.secondsLeft === undefined ? overOr(error) : open(data);
}

export async function giveDateOfBirth(
  form: string,
  dateOfBirth: string,
): Promise<OpenForm | Over | { result: 'wrong' | 'not-a-date' | 'locked' }> {
  const { data, error } = await api.POST('/api/visitor/forms/{form}/date-of-birth', {
    params: { path: { form } },
    body: { dateOfBirth },
    signal: AbortSignal.timeout(SEND),
  });
  if (data?.secondsLeft !== undefined) {
    return open(data);
  }
  switch (error?.code) {
    case 'birth-date-wrong':
      return { result: 'wrong' };
    case 'not-a-date':
      return { result: 'not-a-date' };
    case 'form-locked':
      return { result: 'locked' };
    default:
      return overOr(error);
  }
}

/**
 * Closes the form unsigned.
 *
 * @param version of the details that the Patient saw
 */
export async function returnForm(
  form: string,
  version: number,
  problem: FormProblem,
): Promise<Over | { result: 'returned' | 'changed' }> {
  const { error, response } = await api.POST('/api/visitor/forms/{form}/return', {
    params: { path: { form } },
    body: { version, problem },
    signal: AbortSignal.timeout(SEND),
  });
  if (response.status === 204) {
    return { result: 'returned' };
  }
  // Staff changed the details, or the date of birth, which is asked for again then.
  if (error?.code === 'pack-changed' || error?.code === 'not-allowed') {
    return { result: 'changed' };
  }
  return overOr(error);
}

/**
 * Signs the form. Rejects when nobody knows whether it was signed.
 *
 * @param fingerprint of the words that were on the screen
 */
export async function signForm(
  form: string,
  fingerprint: string,
  signature: Signature,
): Promise<
  | Over
  | { result: 'signed' | 'changed' | 'not-saved' | 'too-often' }
  | { result: 'wrong'; wrong: WrongSignature[] }
> {
  const { error, response } = await api.POST('/api/visitor/forms/{form}/sign', {
    params: { path: { form } },
    // Nobody comes to the signature without having said yes.
    body: { fingerprint, confirmed: true, ...signature },
    signal: AbortSignal.timeout(SIGN),
  });
  if (response.status === 204) {
    return { result: 'signed' };
  }
  if (error && 'wrong' in error) {
    return { result: 'wrong', wrong: error.wrong };
  }
  switch (error?.code) {
    // Other words, another date of birth, or somebody else signs now.
    case 'pack-changed':
    case 'not-allowed':
    case 'someone-else-signs':
      return { result: 'changed' };
    case 'temporarily-unavailable':
    case 'bad-request':
      return { result: 'not-saved' };
    case 'too-many-tries':
      return { result: 'too-often' };
    default:
      return overOr(error);
  }
}

/** Whether this browser signed a form that is closed now. Rejects when the server didn't answer. */
export async function wasSigned(form: string): Promise<boolean> {
  const { data } = await api.POST('/api/visitor/forms/signed', {
    body: { form },
    signal: AbortSignal.timeout(SEND),
  });
  if (data === undefined) {
    throw new Error('No useful answer');
  }
  return data.signed;
}
