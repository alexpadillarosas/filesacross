import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** An entry of the Directory, which all practices share. It doesn't say who added it. */
export type OldPractice = Schemas['OldPractice'];

/** The one of a Request. Without a state, a patient typed it, and it isn't in the Directory. */
export type AskedOldPractice = Schemas['AskedOldPractice'];

/** What isn't there can also come as nothing. */
export const isInDirectory = (one: AskedOldPractice): one is OldPractice =>
  one.state != null && one.phone != null && one.listing != null;

/** As it was typed. */
export interface OldPracticeForm {
  name: string;
  suburb: string;
  /** Empty until somebody chose it. */
  state: Schemas['AustralianState'] | '';
  phone: string;
  listing: string;
  email: string;
}

/** As it would be saved, and the entries that look like it, at most 10. */
export type CheckedOldPractice = Schemas['CheckedOldPractice'];
/** What must be corrected. */
export type WrongEntry = Schemas['WrongEntry'];

const REFUSALS = ['practice-suspended', 'product-off'] as const;
export type Refusal = (typeof REFUSALS)[number];

const refusalOf = (error: { code: string } | undefined) =>
  REFUSALS.find((one) => one === error?.code);

/** The own practice is missing only when somebody else signed in meanwhile. */
const isOfAnother = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-found' || sessionChanged(error);

export type FoundOldPractices = Schemas['FoundOldPractices'];

/** At most 10, the best ones first. Rejects when the server didn't answer. */
export async function searchOldPractices(
  practice: string,
  text: string,
  signal: AbortSignal,
): Promise<FoundOldPractices | Refusal | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/directory/search', {
    params: { path: { practice } },
    body: { text },
    signal,
  });
  if (data?.entries) {
    return data;
  }
  if (isOfAnother(error)) {
    return 'session-changed';
  }
  const refusal = refusalOf(error);
  if (refusal) {
    return refusal;
  }
  throw new Error('No useful answer');
}

/** Saves nothing. Rejects when the server didn't answer. */
export async function checkOldPractice(
  practice: string,
  { state, ...typed }: OldPracticeForm,
): Promise<CheckedOldPractice | { wrong: WrongEntry[] } | Refusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/entries/check',
    {
      params: { path: { practice } },
      body: { ...typed, ...(state && { state }) },
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (data?.similar) {
    return data;
  }
  if (error && 'wrong' in error) {
    return { wrong: error.wrong };
  }
  if (isOfAnother(error)) {
    return 'session-changed';
  }
  const refusal = refusalOf(error);
  if (refusal) {
    return refusal;
  }
  throw new Error('No useful answer');
}

export interface NewOldPractice {
  /** The same each time that this form is sent, so that a lost answer adds nothing twice. */
  form: string;
  /** The email address of whoever typed it. */
  typedBy: string;
  /** What the person saw before saving. */
  checked: CheckedOldPractice;
}

export type AddResult =
  | { added: OldPractice }
  /** Nothing was saved. Not all of these were shown before. */
  | { similar: OldPractice[]; more: boolean }
  /** Nothing was saved. All of these must be corrected. */
  | { wrong: WrongEntry[] }
  /** Nothing was saved now, because this form added this one before. */
  | { earlier: OldPractice }
  /** Nothing was saved, and the practice can add the next one at this moment. */
  | { nextAt: string }
  /** Nothing was saved, and trying again can work. */
  | 'busy'
  | Refusal
  | 'session-changed';

/** Rejects when the server didn't decide. The entry may be there all the same. */
export async function addOldPractice(
  practice: string,
  { form, typedBy, checked }: NewOldPractice,
): Promise<AddResult> {
  const { similar, name, suburb, state, phone, listing, email } = checked;
  const details = { name, suburb, state, phone, listing, ...(email && { email }) };
  const { data, error } = await api.POST('/api/staff/practices/{practice}/directory/entries', {
    params: { path: { practice } },
    body: { form, typedBy, details, shown: similar.map(({ id }) => id) },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.id) {
    return { added: data };
  }
  if (error && 'entries' in error) {
    const [first] = error.entries;
    if (error.code === 'entry-similar') {
      return { similar: error.entries, more: error.more };
    }
    if (first) {
      return { earlier: first };
    }
  }
  if (error && 'wrong' in error) {
    return { wrong: error.wrong };
  }
  if (error?.code === 'temporarily-unavailable') {
    return 'busy';
  }
  if (error && 'nextAt' in error) {
    return { nextAt: error.nextAt };
  }
  if (isOfAnother(error)) {
    return 'session-changed';
  }
  const refusal = refusalOf(error);
  if (refusal) {
    return refusal;
  }
  throw new Error('No useful answer');
}
