import { api } from './client';

export type SignInResult = 'signed-in' | 'refused' | 'too-many-tries';

/** Rejects when the server can't say it, so that nobody is taken for signed out by mistake. */
export async function isSignedIn(signal: AbortSignal): Promise<boolean> {
  const { data, response } = await api.GET('/api/staff/session', { signal });
  if (data?.role) {
    return true;
  }
  if (response.status === 401) {
    return false;
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't decide. The session is in a cookie that this app can't read. */
export async function signIn(
  email: string,
  password: string,
  code: string,
  signal: AbortSignal,
): Promise<SignInResult> {
  const { error, response } = await api.POST('/api/staff/session', {
    body: { email, password, code },
    signal,
  });
  if (response.status === 204) {
    return 'signed-in';
  }
  if (error?.code === 'sign-in-refused' || error?.code === 'bad-request') {
    return 'refused';
  }
  if (error?.code === 'too-many-tries') {
    return 'too-many-tries';
  }
  throw new Error('No useful answer');
}

/** Rejects unless the session has really ended on the server. */
export async function signOut(signal: AbortSignal): Promise<void> {
  const { response } = await api.DELETE('/api/staff/session', { signal });
  // With 401 it had ended before.
  if (response.status !== 204 && response.status !== 401) {
    throw new Error('No useful answer');
  }
}
