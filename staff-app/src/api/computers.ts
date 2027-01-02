import { api } from './client';
import { sessionChanged } from './sessionChanged';

/**
 * Whether this browser needs no code, and whether any can be remembered now. When the server can't
 * say it, the code is asked.
 */
export async function findThisComputer(
  signal: AbortSignal,
): Promise<{ remembered: boolean; possible: boolean }> {
  try {
    const { data } = await api.GET('/api/staff/remembered-computers', { signal });
    return { remembered: data?.remembered === true, possible: data?.possible !== false };
  } catch {
    return { remembered: false, possible: true };
  }
}

/** Only when the server says so, and not when it doesn't answer. */
export async function isNotRemembered(): Promise<boolean> {
  try {
    const { data } = await api.GET('/api/staff/remembered-computers', {
      signal: AbortSignal.timeout(5000),
    });
    return data?.remembered === false;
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
