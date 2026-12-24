import type { Mode } from '@filesacross/ui-tokens/modes';
import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

export interface StoredMode {
  mode: Mode;
  /** Goes up with each choice, so the server notices a press that arrives late. */
  version: number;
}

type Name = components['schemas']['Mode'];
const NAMES = { system: 'SYSTEM', light: 'LIGHT', dark: 'DARK' } as const satisfies Record<
  Mode,
  Name
>;
const MODES = { SYSTEM: 'system', LIGHT: 'light', DARK: 'dark' } as const satisfies Record<
  Name,
  Mode
>;

export const storedMode = (name: Name, version: number): StoredMode => ({
  mode: MODES[name],
  version,
});

/**
 * Rejects when the server didn't decide.
 *
 * @param email of whoever chose. Somebody else can be signed in by now: that is "mode-changed" too.
 * @param version the last one that this page knew. Another choice since then is "mode-changed".
 */
export async function saveMode(
  email: string,
  mode: Mode,
  version: number,
): Promise<StoredMode | 'mode-changed' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/mode', {
    body: { email, mode: NAMES[mode], version },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.mode) {
    return storedMode(data.mode, data.version);
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'mode-changed') {
    return 'mode-changed';
  }
  throw new Error('No useful answer');
}
