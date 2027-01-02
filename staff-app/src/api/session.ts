import { api } from './client';
import { storedMode, type StoredMode } from './mode';
import { storedPalette, type StoredPalette } from './palette';

export type SignInResult = 'signed-in' | 'refused' | 'too-many-tries';

export interface FoundSession {
  state: 'signed-in' | 'new-app' | 'save-codes';
  isSuperAdmin: boolean;
  isPracticeAdmin: boolean;
  /** The own address, once the sign-in is complete. */
  email: string | undefined;
  /** The ID of the practice of whoever belongs to one and is signed in completely. */
  practice: string | undefined;
  /**
   * The practice that the Super Admin acts in, in this tab. Never the one above, which opens the pages
   * about Requests.
   */
  helped: { practice: string; name: string; endsInSeconds: number; suspended: boolean } | undefined;
  /** Whether FilesAcross has suspended the own practice. Then nothing of it is shown. */
  isSuspended: boolean;
  /** Whether FilesAcross has stopped new Requests for the own practice. */
  areNewRequestsStopped: boolean;
  /** This tab says that somebody acts in a practice, but that is over. */
  helpEnded: boolean;
  /** Of the practice, once it has chosen one. Also there before the sign-in is complete. */
  timeZone: string | undefined;
  mode: StoredMode;
  palette: StoredPalette;
  endsInSeconds: number;
  warnInSeconds: number;
}

/** What is shown beside the email address and the password. */
export type Proof =
  { code: string; remember: boolean } | { recoveryCode: string } | 'remembered-computer';

const STATES = { SIGNED_IN: 'signed-in', NEW_APP: 'new-app', SAVE_CODES: 'save-codes' } as const;

/**
 * Nothing when nobody is signed in. Rejects when the server can't say it, so that nobody is taken
 * for signed out by mistake.
 */
export async function findSession(signal: AbortSignal): Promise<FoundSession | undefined> {
  const { data, response } = await api.GET('/api/staff/session', { signal });
  if (data?.role) {
    const { role, state, email, practice, timeZone, mode, modeVersion } = data;
    const { palette, ownPalette, startPalette, paletteVersion } = data;
    const { endsInSeconds, warnInSeconds, helped, helpEnded } = data;
    const { suspended, newRequestsStopped } = data;
    return {
      state: STATES[state],
      isSuperAdmin: role === 'SUPER_ADMIN',
      isPracticeAdmin: role === 'PRACTICE_ADMIN',
      email: email ?? undefined,
      practice: practice ?? undefined,
      helped: helped ?? undefined,
      isSuspended: suspended,
      areNewRequestsStopped: newRequestsStopped,
      helpEnded,
      timeZone: timeZone ?? undefined,
      mode: storedMode(mode, modeVersion),
      palette: storedPalette(palette, ownPalette, startPalette, paletteVersion),
      endsInSeconds,
      warnInSeconds,
    };
  }
  if (response.status === 401) {
    return undefined;
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't decide. The session is in a cookie that this app can't read. */
export async function signIn(
  email: string,
  password: string,
  proof: Proof,
  signal: AbortSignal,
): Promise<SignInResult> {
  const { error, response } = await api.POST('/api/staff/session', {
    body: { email, password, ...(proof === 'remembered-computer' ? {} : proof) },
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
