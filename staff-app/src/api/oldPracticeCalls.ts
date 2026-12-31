import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf } from './requests';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** An Old Practice as it is now, with what the own practice did about its address. */
export type OldPracticeOverview = Schemas['OldPracticeOverview'];
/** A call of the own practice, or of any practice for the Super Admin. */
export type OldPracticeCall = Schemas['OldPracticeCall'];
export type WaitingCalls = Schemas['WaitingCalls'];
/** The calls of all practices, for the Super Admin. */
export type CallsOfPractices = Schemas['CallsOfPractices'];
export type CallOfPractice = Schemas['CallOfPractice'];
/** What is missing. */
export type WrongCall = Schemas['WrongEntryCall'];
/** As it would be saved. */
export type CheckedCall = Schemas['CheckedOldPracticeCall'];

/** As it was typed. */
export interface CallForm {
  called: boolean;
  listing: string;
  email: string;
}

/** Nothing was saved. */
const REFUSALS = [
  'practice-not-checked',
  'practice-suspended',
  'product-off',
  'entry-doubtful',
  'entry-address-stopped',
  'entry-email-stopped',
  'entry-change-waits',
  'form-used',
  'second-person-needed',
  'only-filesacross-confirms',
  'entry-call-decided',
  'temporarily-unavailable',
] as const;
export type CallRefusal = (typeof REFUSALS)[number];

/** Why nothing is shown. */
const HIDDEN = ['practice-suspended', 'product-off'] as const;
export type Hidden = (typeof HIDDEN)[number];

/** Entries never go, so something is missing only when somebody else signed in meanwhile. */
const isOfAnother = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-found' || sessionChanged(error);

export function answerOr<Why extends string>(
  reasons: readonly Why[],
  error: { code: string } | undefined,
): Why | 'session-changed' {
  if (isOfAnother(error)) {
    return 'session-changed';
  }
  const why = reasons.find((one) => one === error?.code);
  if (why) {
    return why;
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't answer, as everything below. */
export async function seeOldPractice(practice: string, entry: string, signal: AbortSignal) {
  const { data, error } = await api.GET(
    '/api/staff/practices/{practice}/directory/entries/{entry}',
    { params: { path: { practice, entry } }, signal },
  );
  return data?.oldPractice ? data : answerOr(HIDDEN, error);
}

/**
 * The same for an address that somebody can have typed or kept, so an entry that isn't there says
 * nothing about who is signed in.
 *
 * @param email of whoever is signed in
 */
export async function findOldPractice(
  practice: string,
  entry: string,
  email: string,
  signal: AbortSignal,
) {
  const { data, error } = await api.GET(
    '/api/staff/practices/{practice}/directory/entries/{entry}',
    { params: { path: { practice, entry } }, signal },
  );
  if (error?.code === 'not-found') {
    const { result } = await refusalOf(error, practice, email, signal);
    return result === 'not-found' ? result : 'session-changed';
  }
  return data?.oldPractice ? data : answerOr(HIDDEN, error);
}

/** What waits for a second person in the own practice, the oldest first, or what came after one. */
export async function findWaitingCalls(
  practice: string,
  after: string | undefined,
  signal: AbortSignal,
) {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/directory/calls/waiting', {
    params: { path: { practice }, query: after === undefined ? {} : { before: after } },
    signal,
  });
  return data?.calls ? data : answerOr(HIDDEN, error);
}

/** Saves nothing. */
export async function checkCall(
  practice: string,
  entry: string,
  typed: CallForm,
): Promise<CheckedCall | { wrong: WrongCall[] } | CallRefusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/entries/{entry}/calls/check',
    {
      params: { path: { practice, entry } },
      body: typed,
      signal: AbortSignal.timeout(20_000),
    },
  );
  if (error && 'wrong' in error) {
    return { wrong: error.wrong };
  }
  return data?.email ? data : answerOr(REFUSALS, error);
}

export interface NewCall {
  /** The same each time that this form is sent, so that a lost answer records nothing twice. */
  form: string;
  /** The email address of whoever typed it. */
  typedBy: string;
  /** What the person saw before saving. */
  checked: CheckedCall;
}

/** It may be saved all the same when this rejects. */
export async function recordCall(
  practice: string,
  entry: string,
  { form, typedBy, checked }: NewCall,
): Promise<
  | OldPracticeOverview
  | { wrong: WrongCall[] }
  | { nextAt: string }
  | CallRefusal
  | 'session-changed'
> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/entries/{entry}/calls',
    {
      params: { path: { practice, entry } },
      body: { form, typedBy, details: { called: true, ...checked } },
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

/** By a second person. It may be decided all the same when this rejects. */
export async function decideCall(
  practice: string,
  call: string,
  listed: boolean,
  /** Of whoever pressed. */
  pressedBy: string,
): Promise<OldPracticeOverview | CallRefusal | 'session-changed'> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/directory/calls/{call}/decide',
    {
      params: { path: { practice, call } },
      body: { listed, pressedBy },
      signal: AbortSignal.timeout(20_000),
    },
  );
  return data?.oldPractice ? data : answerOr(REFUSALS, error);
}

/**
 * What waits in every practice, the oldest first, or what came after one. Only for the Super Admin,
 * as the next two.
 */
export async function findWaitingCallsOfPractices(after: string | undefined, signal: AbortSignal) {
  const { data, error } = await api.GET('/api/staff/directory/calls/waiting', {
    params: { query: after === undefined ? {} : { before: after } },
    signal,
  });
  return data?.calls ? data : answerOr(HIDDEN, error);
}

/** All others, the newest first, or those that are older than one. */
export async function findCallsOfPractices(before: string | undefined, signal: AbortSignal) {
  const { data, error } = await api.GET('/api/staff/directory/calls', {
    params: { query: before === undefined ? {} : { before } },
    signal,
  });
  return data?.calls ? data : answerOr(HIDDEN, error);
}

/** It isn't found when its practice is gone, or when somebody else signed in meanwhile. */
export async function decideCallOfPractice(
  practice: string,
  call: string,
  listed: boolean,
  pressedBy: string,
): Promise<OldPracticeCall | CallRefusal | 'not-found' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/directory/calls/{practice}/{call}/decide', {
    params: { path: { practice, call } },
    body: { listed, pressedBy },
    signal: AbortSignal.timeout(20_000),
  });
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  return data?.id ? data : answerOr(REFUSALS, error);
}
