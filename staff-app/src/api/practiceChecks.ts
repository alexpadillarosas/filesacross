import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** What the Super Admin needs to check one practice, as it is on the server. */
export type PracticeChecks = Schemas['PracticeChecks'];
export type RecordedCheck = Schemas['CheckAnswer'];
export type PracticeAdmin = Schemas['PracticeAdminAnswer'];
export type CheckKind = Schemas['PracticeCheck'];
export type LastChecked = Schemas['LastChecked'];
/** What must be corrected before anything is recorded. */
export type WrongCheck = Schemas['WrongCheck'];
/** What the people of a practice see of its checks. */
export type Standing = Schemas['Standing'];

/** What the page had shown, so that nobody records a check of something that they didn't see. */
type Seen = Pick<Schemas['AbnRequest'], 'version' | 'timesRecorded'>;
export type AbnCheck = Omit<Schemas['AbnRequest'], keyof Seen>;
export type ListingCheck = Omit<Schemas['ListingRequest'], keyof Seen>;
export type CallCheck = Omit<Schemas['CallRequest'], keyof Seen>;

const REASONS = ['details-changed', 'check-changed', 'practice-not-ready'] as const;
export type CheckProblem = (typeof REASONS)[number];

/** Nothing was recorded, except with "done". */
export type CheckResult =
  | { result: 'done'; now: PracticeChecks }
  | { result: 'refused'; reason: CheckProblem }
  | { result: 'wrong'; wrong: WrongCheck[] }
  | { result: 'session-changed' };

function resultOf(
  now: PracticeChecks | undefined,
  error: { code: string } | { code: string; wrong: WrongCheck[] } | undefined,
): CheckResult {
  if (now?.checks) {
    return { result: 'done', now };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  if (error?.code === 'check-wrong' && 'wrong' in error) {
    return { result: 'wrong', wrong: error.wrong };
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return { result: 'refused', reason };
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't answer. */
export async function findChecks(
  practice: string,
  signal: AbortSignal,
): Promise<PracticeChecks | 'not-found' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/checks', {
    params: { path: { practice } },
    signal,
  });
  if (data?.checks) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  throw new Error('No useful answer');
}

/** For the details on this page, and in the place of the check that it showed. */
const request = <T extends object>(
  practice: string,
  shown: PracticeChecks,
  kind: CheckKind,
  check: T,
) => ({
  params: { path: { practice } },
  signal: AbortSignal.timeout(20_000),
  body: {
    ...check,
    version: shown.version,
    timesRecorded: shown.checks.find((one) => one.kind === kind)?.timesRecorded ?? 0,
  },
});

/** Rejects when the server didn't decide. The same can be sent again without harm, also below. */
export async function recordAbn(
  practice: string,
  shown: PracticeChecks,
  check: AbnCheck,
): Promise<CheckResult> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/checks/abn',
    request(practice, shown, 'ABN', check),
  );
  return resultOf(data, error);
}

export async function recordListing(
  practice: string,
  shown: PracticeChecks,
  check: ListingCheck,
): Promise<CheckResult> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/checks/listing',
    request(practice, shown, 'LISTING', check),
  );
  return resultOf(data, error);
}

export async function recordCall(
  practice: string,
  shown: PracticeChecks,
  check: CallCheck,
): Promise<CheckResult> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/checks/call',
    request(practice, shown, 'CALL', check),
  );
  return resultOf(data, error);
}
