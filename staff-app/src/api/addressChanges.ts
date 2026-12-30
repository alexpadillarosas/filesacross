import { api } from './client';
import type { components } from './generated/staff';
import {
  answerOr,
  type CallForm,
  type CheckedCall,
  type OldPracticeOverview,
  type WrongCall,
} from './oldPracticeCalls';

type Schemas = components['schemas'];

/** A proposal of the own practice, or of any practice for the Super Admin. */
export type AddressChange = Schemas['OldPracticeChange'];
/** The proposals of all practices, for the Super Admin. */
export type ChangesOfPractices = Schemas['ChangesOfPractices'];
export type ChangeOfPractice = Schemas['ChangeOfPractice'];

/** As it would be saved, with the address that it would replace. */
export interface CheckedChange extends CheckedCall {
  oldEmail: string;
}

/** Nothing was saved. */
const REFUSALS = [
  'practice-not-checked',
  'practice-suspended',
  'product-off',
  'entry-doubtful',
  'entry-no-address',
  'entry-same-address',
  'entry-own-email',
  'entry-email-stopped',
  'entry-change-waits',
  'address-changed',
  'form-used',
  'second-person-needed',
  'not-the-proposer',
  'only-filesacross-confirms',
  'entry-change-decided',
  'entry-change-not-last',
  'temporarily-unavailable',
] as const;
export type ChangeRefusal = (typeof REFUSALS)[number];

const HIDDEN = ['practice-suspended', 'product-off'] as const;

/** Rejects when the server didn't answer, as everything below. What nobody has decided yet. */
export async function findWaitingChanges(practice: string, signal: AbortSignal) {
  const { data, error } = await api.GET(
    '/api/staff/practices/{practice}/directory/changes/waiting',
    { params: { path: { practice } }, signal },
  );
  return data?.changes ?? answerOr(HIDDEN, error);
}

/** Saves nothing. */
export async function checkChange(
  practice: string,
  entry: string,
  typed: CallForm,
): Promise<CheckedChange | { wrong: WrongCall[] } | ChangeRefusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/entries/{entry}/changes/check',
    {
      params: { path: { practice, entry } },
      body: typed,
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (error && 'wrong' in error) {
    return { wrong: error.wrong };
  }
  return data?.newEmail
    ? { oldEmail: data.oldEmail, listing: data.listing, email: data.newEmail }
    : answerOr(REFUSALS, error);
}

export interface NewChange {
  /** The same each time that this form is sent, so that a lost answer proposes nothing twice. */
  form: string;
  /** The email address of whoever typed it. */
  typedBy: string;
  /** What the person saw before saving. */
  checked: CheckedChange;
}

/** It may be saved all the same when this rejects. */
export async function proposeChange(
  practice: string,
  entry: string,
  { form, typedBy, checked: { oldEmail, listing, email } }: NewChange,
): Promise<
  | OldPracticeOverview
  | { wrong: WrongCall[] }
  | { nextAt: string }
  | ChangeRefusal
  | 'session-changed'
> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/entries/{entry}/changes',
    {
      params: { path: { practice, entry } },
      body: { form, typedBy, oldEmail, details: { called: true, listing, email } },
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (error && 'wrong' in error) {
    return { wrong: error.wrong };
  }
  if (error && 'nextAt' in error) {
    return { nextAt: error.nextAt };
  }
  return data?.oldPractice ? data : answerOr(REFUSALS, error);
}

/** By a second person. It may be decided all the same when this rejects, as with the next ones. */
export async function decideChange(
  practice: string,
  change: string,
  approved: boolean,
  /** Of whoever pressed. */
  pressedBy: string,
): Promise<OldPracticeOverview | ChangeRefusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/changes/{change}/decide',
    {
      params: { path: { practice, change } },
      body: { approved, pressedBy },
      signal: AbortSignal.timeout(20_000),
    },
  );
  return data?.oldPractice ? data : answerOr(REFUSALS, error);
}

/** By whoever proposed it. */
export async function takeBackChange(
  practice: string,
  change: string,
  pressedBy: string,
): Promise<OldPracticeOverview | ChangeRefusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/changes/{change}/take-back',
    {
      params: { path: { practice, change } },
      body: { pressedBy },
      signal: AbortSignal.timeout(20_000),
    },
  );
  return data?.oldPractice ? data : answerOr(REFUSALS, error);
}

/**
 * What waits in every practice, the oldest first, or what came after one. Only for the Super Admin,
 * as everything below.
 */
export async function findWaitingChangesOfPractices(
  after: string | undefined,
  signal: AbortSignal,
) {
  const { data, error } = await api.GET('/api/staff/directory/changes/waiting', {
    params: { query: after === undefined ? {} : { before: after } },
    signal,
  });
  return data?.changes ? data : answerOr(HIDDEN, error);
}

/** All others, the newest first, or those that are older than one. */
export async function findEndedChangesOfPractices(before: string | undefined, signal: AbortSignal) {
  const { data, error } = await api.GET('/api/staff/directory/changes/ended', {
    params: { query: before === undefined ? {} : { before } },
    signal,
  });
  return data?.changes ? data : answerOr(HIDDEN, error);
}

type OfPractice = Promise<AddressChange | ChangeRefusal | 'not-found' | 'session-changed'>;

/** It isn't found when its practice is gone, or when somebody else signed in meanwhile. */
export async function decideChangeOfPractice(
  practice: string,
  change: string,
  approved: boolean,
  pressedBy: string,
): OfPractice {
  const { data, error } = await api.POST(
    '/api/staff/directory/changes/{practice}/{change}/decide',
    {
      params: { path: { practice, change } },
      body: { approved, pressedBy },
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  return data?.id ? data : answerOr(REFUSALS, error);
}

/** The Old Practice has its earlier address again. */
export async function reverseChangeOfPractice(
  practice: string,
  change: string,
  pressedBy: string,
): OfPractice {
  const { data, error } = await api.POST(
    '/api/staff/directory/changes/{practice}/{change}/reverse',
    {
      params: { path: { practice, change } },
      body: { pressedBy },
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  return data?.id ? data : answerOr(REFUSALS, error);
}
