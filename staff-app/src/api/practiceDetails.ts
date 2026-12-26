import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

/** What a practice says about itself, as it is on the server. */
export type PracticeDetails = components['schemas']['PracticeDetails'];
export type NewReplyInbox = components['schemas']['NewReplyInbox'];
/** What was typed, with the version that the page had shown. */
export type TypedDetails = components['schemas']['DetailsRequest'];
export type AustralianState = components['schemas']['AustralianState'];
/** What must be corrected before anything is saved. */
export type WrongDetail = components['schemas']['WrongDetail'];
export type TimeZoneName = NonNullable<PracticeDetails['timeZone']>;

const REASONS = [
  'email-wrong',
  'wrong-code',
  'code-too-old',
  'too-many-tries',
  'details-changed',
  'address-hopeless',
  'practice-suspended',
] as const;
export type DetailsProblem = (typeof REASONS)[number];

export type DetailsResult =
  | { result: 'done'; now: PracticeDetails }
  | { result: 'refused'; reason: DetailsProblem }
  /** Nothing was saved. */
  | { result: 'details-wrong'; wrong: WrongDetail[] }
  /** Nothing was sent. */
  | { result: 'code-limit'; nextAt: string }
  | { result: 'session-changed' };

function resultOf(
  now: PracticeDetails | undefined,
  error:
    | { code: string }
    | { code: string; nextAt: string }
    | { code: string; wrong: WrongDetail[] }
    | undefined,
): DetailsResult {
  if (now?.missing) {
    return { result: 'done', now };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  if (error?.code === 'code-limit' && 'nextAt' in error) {
    return { result: error.code, nextAt: error.nextAt };
  }
  if (error?.code === 'details-wrong' && 'wrong' in error) {
    return { result: error.code, wrong: error.wrong };
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return { result: 'refused', reason };
  }
  throw new Error('No useful answer');
}

const request = (practice: string) => ({
  params: { path: { practice } },
  signal: AbortSignal.timeout(20_000),
});

/** Rejects when the server didn't answer. */
export async function findDetails(
  practice: string,
  signal: AbortSignal,
): Promise<PracticeDetails | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/details', {
    params: { path: { practice } },
    signal,
  });
  if (data?.missing) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't decide. The same can be sent again without harm, also below. */
export async function saveDetails(practice: string, details: TypedDetails): Promise<DetailsResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/details', {
    ...request(practice),
    body: details,
  });
  return resultOf(data, error);
}

/**
 * The address is used only after its code was entered.
 *
 * @param seen the ID of the Reply Inbox that the page showed
 */
export async function saveReplyInbox(
  practice: string,
  address: string,
  seen: string | undefined,
): Promise<DetailsResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/reply-inbox', {
    ...request(practice),
    body: { address, ...(seen && { seen }) },
  });
  return resultOf(data, error);
}

export async function sendAnotherCode(
  practice: string,
  { id: inbox, codesSent }: NewReplyInbox,
): Promise<DetailsResult> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/reply-inbox/another-code',
    { ...request(practice), body: { inbox, codesSent } },
  );
  return resultOf(data, error);
}

export async function confirmReplyInbox(
  practice: string,
  inbox: string,
  code: string,
): Promise<DetailsResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/reply-inbox/confirm', {
    ...request(practice),
    body: { inbox, code },
  });
  return resultOf(data, error);
}

/** The address that waits isn't wanted any more. The one in use stays. */
export async function withdrawReplyInbox(practice: string, inbox: string): Promise<DetailsResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/reply-inbox/withdraw', {
    ...request(practice),
    body: { inbox },
  });
  return resultOf(data, error);
}
