import { api } from './client';

export interface OpenedSetUp {
  email: string;
  /** For the authenticator app, in Base32. */
  key: string;
}
/** A link of the private command for the Super Admin sets up two passkeys, once there were some. */
export interface OpenedForPasskeys {
  email: string;
  key?: undefined;
}

const REASONS = ['password-too-short', 'password-too-long', 'wrong-code', 'link-refused'] as const;
export type SetUpResult = 'finished' | (typeof REASONS)[number];

/** Nothing when the link can't be used. Rejects when the server didn't decide. */
export async function openSetUp(
  token: string,
): Promise<OpenedSetUp | OpenedForPasskeys | undefined> {
  const { data, error } = await api.POST('/api/staff/set-up/open', {
    body: { token },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.email) {
    const { email, key } = data;
    return key ? { email, key } : { email };
  }
  if (error?.code === 'link-refused' || error?.code === 'bad-request') {
    return undefined;
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't decide. */
export async function finishSetUp(
  token: string,
  password: string,
  code: string,
): Promise<SetUpResult> {
  const { error, response } = await api.POST('/api/staff/set-up/finish', {
    body: { token, password, code },
    signal: AbortSignal.timeout(20_000),
  });
  const reason = REASONS.find((one) => one === error?.code);
  if (response.status !== 204 && !reason) {
    throw new Error('No useful answer');
  }
  return reason ?? 'finished';
}
