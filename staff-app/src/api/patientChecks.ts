import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** That Staff compared the details of the Patient, also when it doesn't count any more. */
export type PatientCheck = Schemas['PatientCheck'];
export type PatientCheckKind = PatientCheck['kind'];
/** What was missing. */
export type WrongPatientCheck = Schemas['WrongPatientCheck'];
/** What must be done before anything of a signature can be sent. */
export type MissingForSending = Schemas['MissingForSending'];

/** Nothing was saved. */
const REFUSALS = ['pack-changed', 'patient-check-changed', 'pack-sent', 'pack-ended'] as const;

export type PatientCheckResult =
  | OpenResult<PatientCheck>
  | { result: 'wrong'; why: WrongPatientCheck }
  | { result: (typeof REFUSALS)[number] };

interface Answer {
  data?: PatientCheck;
  error?: { code: string } | Schemas['PatientCheckProblem'] | Schemas['RequestLimitProblem'];
}

/** Rejects when the server didn't decide. */
async function resultOf(
  { data, error }: Answer,
  practice: string,
  email: string,
  signal: AbortSignal,
): Promise<PatientCheckResult> {
  if (data?.version !== undefined) {
    return { result: 'done', shown: data };
  }
  if (error && 'why' in error) {
    return { result: 'wrong', why: error.why };
  }
  const refusal = REFUSALS.find((one) => one === error?.code);
  return refusal ? { result: refusal } : refusalOf(error, practice, email, signal);
}

export interface Compared {
  /** Of the details that were on the page when they were compared. */
  packVersion: number;
  /** Of the check that is on the page, or 0 for none. */
  version: number;
  /** Nothing when nobody chose it. */
  kind: PatientCheckKind | undefined;
  /** Whether the practice knew the Patient before. Only for its own file. */
  knownBefore: boolean | undefined;
}

/**
 * Rejects when the server didn't decide. The same can then be sent again, and is recorded once.
 *
 * @param recordedBy the email address of whoever pressed
 */
export async function recordPatientCheck(
  practice: string,
  pack: string,
  recordedBy: string,
  { packVersion, version, kind, knownBefore }: Compared,
): Promise<PatientCheckResult> {
  const signal = AbortSignal.timeout(20_000);
  const answer = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/patient-check',
    {
      params: { path: { practice, pack } },
      body: {
        packVersion,
        version,
        recordedBy,
        ...(kind && { kind }),
        ...(knownBefore !== undefined && { knownBefore }),
      },
      signal,
    },
  );
  return resultOf(answer, practice, recordedBy, signal);
}

/** As above, and it is withdrawn once. */
export async function withdrawPatientCheck(
  practice: string,
  pack: string,
  withdrawnBy: string,
  version: number,
): Promise<PatientCheckResult> {
  const signal = AbortSignal.timeout(20_000);
  const answer = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/patient-check/withdraw',
    { params: { path: { practice, pack } }, body: { version, withdrawnBy }, signal },
  );
  return resultOf(answer, practice, withdrawnBy, signal);
}
