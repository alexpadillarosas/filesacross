import { api } from './client';
import type { OldPractice } from './directory';
import type { components } from './generated/staff';
import { findSession } from './session';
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
  /** A chosen Old Practice is the same one as another entry, which stays. */
  | { result: 'entry-merged'; chosen: OldPractice; staying: OldPractice }
  /** FilesAcross didn't accept a chosen Old Practice. */
  | { result: 'entry-rejected'; chosen: OldPractice }
  /** The practice can start more at this moment. */
  | { result: 'limit'; nextAt: string }
  /** It was saved already, and the person opened too many to see it. */
  | { result: 'opening-limit'; nextAt: string }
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
    const { code, nextAt } = error;
    return { result: code === 'opening-limit' ? code : 'limit', nextAt };
  }
  if (error && 'requests' in error) {
    const { code, requests, chosen, staying } = error;
    if (code === 'entry-merged' && chosen && staying) {
      return { result: code, chosen, staying };
    }
    if (code === 'entry-rejected' && chosen) {
      return { result: code, chosen };
    }
    if (code === 'request-exists' || code === 'form-used') {
      return { result: code, requests };
    }
  }
  const reason = REFUSALS.find((one) => one === error?.code);
  if (reason) {
    return { result: 'refused', reason };
  }
  // A Request goes only weeks after it ended, so it is missing when somebody else signed in meanwhile.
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
  page: string,
  prepared: Prepared,
): Promise<SaveResult> {
  return resultOf(
    await api.POST('/api/staff/practices/{practice}/signing-packs/{pack}', {
      params: { path: { practice, pack } },
      body: { version, page, ...prepared },
      signal: AbortSignal.timeout(20_000),
    }),
  );
}

export async function changeAppointment(
  practice: string,
  { id: pack, version }: SigningPack,
  { page, openedBy: typedBy }: OpenedBy,
  appointment: string,
): Promise<SaveResult> {
  return resultOf(
    await api.POST('/api/staff/practices/{practice}/signing-packs/{pack}/appointment', {
      params: { path: { practice, pack } },
      body: { version, page, typedBy, appointment },
      signal: AbortSignal.timeout(20_000),
    }),
  );
}

/** The same page of the same person gives the same ID each time, and is recorded once. */
export interface OpenedBy {
  page: string;
  /** The email address of whoever sees it. */
  openedBy: string;
}

type Refused =
  | { result: 'limit'; nextAt: string }
  | { result: 'not-found' | 'practice-suspended' }
  | { result: 'session-changed' };
export type OpenResult<Shown> = { result: 'done'; shown: Shown } | Refused;

/**
 * The server doesn't say why something isn't there. Asking it who is signed in tells apart whether it
 * belongs to nobody here, or this page belongs to somebody else.
 */
async function isOfAnother(practice: string, email: string, signal: AbortSignal): Promise<boolean> {
  const found = await findSession(signal);
  return found?.state !== 'signed-in' || found.practice !== practice || found.email !== email;
}

/** Rejects when the server didn't decide. */
export async function refusalOf(
  error: { code: string } | Schemas['RequestLimitProblem'] | undefined,
  practice: string,
  email: string,
  signal: AbortSignal,
): Promise<Refused> {
  if (error && 'nextAt' in error) {
    return { result: 'limit', nextAt: error.nextAt };
  }
  if (error?.code === 'practice-suspended') {
    return { result: error.code };
  }
  if (error?.code === 'not-found') {
    const isAnother = await isOfAnother(practice, email, signal);
    return { result: isAnother ? 'session-changed' : error.code };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  throw new Error('No useful answer');
}

/** Records who opened the form, for each of its Requests. Rejects when the server didn't answer. */
export async function findRequests(
  practice: string,
  pack: string,
  opened: OpenedBy,
  signal: AbortSignal,
): Promise<OpenResult<SigningPack>> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/open',
    { params: { path: { practice, pack } }, body: opened, signal },
  );
  return data?.requests
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, opened.openedBy, signal);
}

/** One row of a list. */
export type ListedRequest = Schemas['ListedRequest'];
/** Where a list goes on. */
export type RequestPlace = Schemas['RequestPlace'];
/** Everything about one. */
export type OpenedRequest = Schemas['OpenedRequest'];
export type HistoryEntry = Schemas['RequestHistoryEntry'];
/** Signed Requests whose time to be sent ran out during a suspension. */
export type EndedMeanwhile = Schemas['EndedMeanwhile'];

/** Rejects when the server didn't answer. */
export async function listRequests(
  practice: string,
  email: string,
  list: 'OPEN' | 'FINISHED',
  after: RequestPlace | undefined,
  signal: AbortSignal,
): Promise<Schemas['RequestList'] | 'practice-suspended' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/requests/list', {
    params: { path: { practice } },
    body: { list, ...(after && { after }) },
    signal,
  });
  if (data?.requests) {
    return data;
  }
  const { result } = await refusalOf(error, practice, email, signal);
  if (result === 'session-changed' || result === 'practice-suspended') {
    return result;
  }
  // The own practice is always there.
  throw new Error('No useful answer');
}

/** What a search finds. */
export type FoundRequests = Schemas['FoundRequests'];
/** Where the answer of a search goes on. */
export type FoundPlace = Schemas['FoundRequestPlace'];

/** So long after "try again soon", in milliseconds. */
const SOON = 1000;

/**
 * The words travel in the body, never in the address. Rejects when the server didn't answer.
 *
 * @param rows how many at most
 */
export async function searchRequests(
  practice: string,
  email: string,
  {
    text,
    statuses,
  }: Pick<Schemas['RequestSearchQuestion'], 'text'> & {
    statuses: readonly NonNullable<ListedRequest['status']>[];
  },
  after: FoundPlace | undefined,
  rows: number,
  signal: AbortSignal,
): Promise<FoundRequests | 'practice-suspended' | 'session-changed'> {
  const ask = () =>
    api.POST('/api/staff/practices/{practice}/requests/search', {
      params: { path: { practice } },
      body: { text, statuses: [...statuses], rows, ...(after && { after }) },
      signal,
    });
  let { data, error } = await ask();
  if (error?.code === 'temporarily-unavailable') {
    // Others ask at the same moment, which is over soon.
    await new Promise((resolve) => setTimeout(resolve, SOON));
    signal.throwIfAborted();
    ({ data, error } = await ask());
  }
  if (data?.found) {
    return data;
  }
  const { result } = await refusalOf(error, practice, email, signal);
  if (result === 'session-changed' || result === 'practice-suspended') {
    return result;
  }
  // The own practice is always there.
  throw new Error('No useful answer');
}

/** Records who opened it. Rejects when the server didn't answer. */
export async function openRequest(
  practice: string,
  request: string,
  opened: OpenedBy,
  signal: AbortSignal,
): Promise<OpenResult<OpenedRequest>> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/open',
    { params: { path: { practice, request } }, body: opened, signal },
  );
  return data?.history
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, opened.openedBy, signal);
}

/** For the page that is open. Rejects when the server didn't answer. */
export async function earlierHistory(
  practice: string,
  request: string,
  opened: OpenedBy,
  /** The entry after which to go on. */
  before: string,
  signal: AbortSignal,
): Promise<OpenResult<Schemas['EarlierHistory']>> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/history',
    { params: { path: { practice, request } }, body: { ...opened, before }, signal },
  );
  return data?.history
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, opened.openedBy, signal);
}

/** Only for Practice Admins. Rejects when the server didn't answer. */
export async function whoOpenedRequest(
  practice: string,
  email: string,
  request: string,
  /** The opening after which to go on. */
  before: string | undefined,
  signal: AbortSignal,
): Promise<OpenResult<Schemas['RequestOpenings']>> {
  const { data, error } = await api.GET(
    '/api/staff/practices/{practice}/requests/{request}/viewed-by',
    { params: { path: { practice, request }, query: before ? { before } : {} }, signal },
  );
  return data?.openings
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, email, signal);
}
