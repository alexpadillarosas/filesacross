import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

export type Practice = components['schemas']['Practice'];
export type OwnPractice = components['schemas']['OwnPractice'];

/** Every practice, by name. Rejects when the server didn't answer. */
export async function listPractices(signal: AbortSignal): Promise<Practice[] | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices', { signal });
  if (data?.practices) {
    return data.practices;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** For a person of a practice. Rejects when the server didn't answer. */
export async function findOwnPractice(
  practice: string,
  signal: AbortSignal,
): Promise<OwnPractice | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}', {
    params: { path: { practice } },
    signal,
  });
  if (data?.name) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

export interface NewPractice {
  /** The same each time that this form is sent, so that a lost answer creates nothing twice. */
  form: string;
  name: string;
  abn: string;
  /** The IDs of the practices with this ABN that the person was told about. */
  sharesAbnWith: string[];
}

export interface NamedPractice {
  id: string;
  name: string;
}

const REASONS = ['name-missing', 'name-too-long', 'abn-not-11-digits', 'abn-wrong'] as const;
export type WrongDetail = (typeof REASONS)[number];

export type NewPracticeResult =
  | { result: 'created'; name: string }
  | { result: 'wrong'; reason: WrongDetail }
  /** Nothing was created. These practices have the same ABN, and not all were in the request. */
  | { result: 'abn-in-use'; practices: NamedPractice[] }
  /** Nothing was created now, because this form created this practice before. */
  | { result: 'form-used'; practices: NamedPractice[] }
  | { result: 'session-changed' };

/** Rejects when the server didn't decide. The practice may be there all the same. */
export async function createPractice(practice: NewPractice): Promise<NewPracticeResult> {
  const { data, error } = await api.POST('/api/staff/practices', {
    body: practice,
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.name) {
    return { result: 'created', name: data.name };
  }
  if (sessionChanged(error)) {
    return { result: 'session-changed' };
  }
  if (
    error &&
    'practices' in error &&
    (error.code === 'abn-in-use' || error.code === 'form-used')
  ) {
    return { result: error.code, practices: error.practices };
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return { result: 'wrong', reason };
  }
  throw new Error('No useful answer');
}
