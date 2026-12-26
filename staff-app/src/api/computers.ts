import { api } from './client';
import { sessionChanged } from './sessionChanged';

/** Whether this browser needs no code. When the server can't say it, the code is asked. */
export async function isComputerRemembered(signal: AbortSignal): Promise<boolean> {
  try {
    const { data } = await api.GET('/api/staff/remembered-computers', { signal });
    return data?.remembered === true;
  } catch {
    return false;
  }
}

/** Rejects unless every computer is really forgotten. */
export async function forgetComputers(): Promise<'forgotten' | 'session-changed'> {
  const { error, response } = await api.DELETE('/api/staff/remembered-computers', {
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status === 204) {
    return 'forgotten';
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
