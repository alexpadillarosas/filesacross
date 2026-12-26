import { api } from './client';
import { sessionChanged } from './sessionChanged';
import type { OpenedSetUp } from './setUp';

/** Makes a new key. Rejects when the server didn't answer. */
export async function openNewApp(): Promise<OpenedSetUp | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/new-app/open', {
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.key) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't decide. */
export async function finishNewApp(
  code: string,
): Promise<'connected' | 'wrong-code' | 'key-replaced' | 'session-changed'> {
  const { error, response } = await api.POST('/api/staff/new-app/finish', {
    body: { code },
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status === 204) {
    return 'connected';
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'wrong-code' || error?.code === 'key-replaced') {
    return error.code;
  }
  throw new Error('No useful answer');
}
