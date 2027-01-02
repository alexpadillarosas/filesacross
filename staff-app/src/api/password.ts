import { api } from './client';
import { sessionChanged } from './sessionChanged';

const REASONS = [
  'password-too-short',
  'password-too-long',
  'password-same',
  'too-many-tries',
] as const;
export type PasswordProblem = 'refused' | (typeof REASONS)[number];
/** Changed too often within a day. It can be changed again at this moment. */
export interface PasswordLimit {
  nextAt: string;
}

/** Rejects when the server didn't decide. */
export async function changePassword(
  password: string,
  code: string,
  newPassword: string,
): Promise<'changed' | PasswordProblem | PasswordLimit | 'session-changed'> {
  const { error, response } = await api.POST('/api/staff/password', {
    body: { password, code, newPassword },
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status === 204) {
    return 'changed';
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'sign-in-refused') {
    return 'refused';
  }
  if (error && 'nextAt' in error && typeof error.nextAt === 'string') {
    return { nextAt: error.nextAt };
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return reason;
  }
  throw new Error('No useful answer');
}
