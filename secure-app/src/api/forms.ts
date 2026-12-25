import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** What the form says about the Patient, the practice and each Old Practice. */
export type SignerForm = Schemas['SignerForm'];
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
export type Over = { result: 'closed' } | { result: 'stopped' };

const LOOK = 4000;
const SEND = 20_000;

/** Rejects when the server didn't decide. */
function overOr(error: { code: string } | undefined): Over {
  switch (error?.code) {
    // "Not found" when this browser opened another one since then, also of the same form.
    case 'not-signed-in':
    case 'not-found':
      return { result: 'closed' };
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
): Promise<{ result: 'opened'; form: string; now: OpenForm } | { result: 'refused' }> {
  const { data, error } = await api.POST('/api/visitor/forms/open', {
    body: { code },
    signal: AbortSignal.timeout(SEND),
  });
  if (data?.form) {
    const { form, ...now } = data;
    return { result: 'opened', form, now: open(now) };
  }
  if (error?.code === 'link-refused' || error?.code === 'bad-request') {
    return { result: 'refused' };
  }
  throw new Error('No useful answer');
}

/**
 * Closes the form that this page had open, and never a newer one of another page. A page that knows
 * of none closes whatever this browser still has open.
 */
export async function leaveForm(form: string | undefined): Promise<void> {
  await api.POST('/api/visitor/forms/leave', {
    body: form === undefined ? {} : { form },
    signal: AbortSignal.timeout(SEND),
  });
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
