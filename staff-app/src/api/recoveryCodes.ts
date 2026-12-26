import { api } from './client';
import { sessionChanged } from './sessionChanged';

/** Codes that were just made. They work when they are confirmed. */
export interface NewCodes {
  set: string;
  codes: string[];
  /** Whose they are, and when they were made, by the clock of the server. */
  email: string;
  madeAt: string;
}

const wait = () => AbortSignal.timeout(20_000);

/** For a sign-in that misses only this. Rejects when the server didn't answer. */
export async function makeFirstCodes(): Promise<NewCodes | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/recovery-codes/first', { signal: wait() });
  if (data?.codes) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** For a signed-in person, whose earlier codes stop working. Rejects when the server didn't decide. */
export async function makeNewCodes(
  password: string,
  code: string,
): Promise<NewCodes | 'refused' | 'too-many-tries' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/recovery-codes', {
    body: { password, code },
    signal: wait(),
  });
  if (data?.codes) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'sign-in-refused') {
    return 'refused';
  }
  if (error?.code === 'too-many-tries') {
    return 'too-many-tries';
  }
  throw new Error('No useful answer');
}

/** From then on only these codes work. Rejects when the server didn't decide. */
export async function confirmCodes(set: string): Promise<'saved' | 'replaced' | 'session-changed'> {
  const { error, response } = await api.POST('/api/staff/recovery-codes/saved', {
    body: { set },
    signal: wait(),
  });
  if (response.status === 204) {
    return 'saved';
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'codes-replaced') {
    return 'replaced';
  }
  throw new Error('No useful answer');
}
