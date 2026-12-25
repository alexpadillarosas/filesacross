import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** What one signature is for: a Patient, and one Request for each Old Practice. */
export type SigningPack = Schemas['SigningPack'];
export type PreparedRequest = Schemas['PreparedRequest'];
/** One that was there before. */
export type ExistingRequest = Schemas['ExistingRequest'];
/** As it was typed. */
export type RequestDetails = Schemas['RequestDetails'];
/** What must be corrected. */
export type WrongRequest = Schemas['WrongRequest'];

/** Nothing was saved. */
const REFUSALS = [
  'practice-suspended',
  'product-off',
  'temporarily-unavailable',
  'pack-changed',
  'pack-signed',
  'pack-ended',
] as const;
export type Refusal = (typeof REFUSALS)[number];

export type SaveResult =
  | { result: 'done'; now: SigningPack }
  /** All of these must be corrected. One form may name this many Old Practices. */
  | { result: 'wrong'; wrong: WrongRequest[]; most: number }
  /** Not all of these open Requests for the same Patient were shown before. */
  | { result: 'request-exists'; requests: ExistingRequest[] }
  /** This form prepared these before, with other details. */
  | { result: 'form-used'; requests: ExistingRequest[] }
  /** The practice can start more at this moment. */
  | { result: 'limit'; nextAt: string }
  | { result: 'refused'; reason: Refusal }
  | { result: 'session-changed' };

interface Answer {
  data?: SigningPack;
  error?:
    | { code: string }
    | Schemas['WrongRequestProblem']
    | Schemas['RequestConflictProblem']
    | Schemas['RequestLimitProblem'];
}

/** Rejects when the server didn't decide. It may be saved all the same. */
function resultOf({ data, error }: Answer): SaveResult {
  if (data?.requests) {
    return { result: 'done', now: data };
  }
  if (error && 'wrong' in error) {
    return { result: 'wrong', wrong: error.wrong, most: error.most };
  }
  if (error && 'nextAt' in error) {
    return { result: 'limit', nextAt: error.nextAt };
  }
  if (error && 'requests' in error) {
    const { code, requests } = error;
    if (code === 'request-exists' || code === 'form-used') {
      return { result: code, requests };
    }
  }
  const reason = REFUSALS.find((one) => one === error?.code);
  if (reason) {
    return { result: 'refused', reason };
  }
  // Nobody removes a Request, so it is missing only when somebody else signed in meanwhile.
  if (error?.code === 'not-found' || sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  throw new Error('No useful answer');
}

export interface Prepared {
  /** The email address of whoever typed it. */
  typedBy: string;
  details: RequestDetails;
  /** Their IDs. */
  oldPractices: string[];
  /** The IDs of open Requests for the same Patient that the person has seen. */
  shown: string[];
}

export async function prepareRequests(
  practice: string,
  /** The same each time that this form is sent, so that a lost answer prepares nothing twice. */
  form: string,
  prepared: Prepared,
): Promise<SaveResult> {
  return resultOf(
    await api.POST('/api/staff/practices/{practice}/signing-packs', {
      params: { path: { practice } },
      body: { form, ...prepared },
      signal: AbortSignal.timeout(20_000),
    }),
  );
}

export async function changeRequests(
  practice: string,
  { id: pack, version }: SigningPack,
  prepared: Prepared,
): Promise<SaveResult> {
  return resultOf(
    await api.POST('/api/staff/practices/{practice}/signing-packs/{pack}', {
      params: { path: { practice, pack } },
      body: { version, ...prepared },
      signal: AbortSignal.timeout(20_000),
    }),
  );
}

export async function changeAppointment(
  practice: string,
  { id: pack, version }: SigningPack,
  typedBy: string,
  appointment: string,
): Promise<SaveResult> {
  return resultOf(
    await api.POST('/api/staff/practices/{practice}/signing-packs/{pack}/appointment', {
      params: { path: { practice, pack } },
      body: { version, typedBy, appointment },
      signal: AbortSignal.timeout(20_000),
    }),
  );
}

/** Rejects when the server didn't answer. */
export async function findRequests(
  practice: string,
  pack: string,
  signal: AbortSignal,
): Promise<SigningPack | 'not-found' | 'practice-suspended' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/signing-packs/{pack}', {
    params: { path: { practice, pack } },
    signal,
  });
  if (data?.requests) {
    return data;
  }
  if (error?.code === 'not-found' || error?.code === 'practice-suspended') {
    return error.code;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
