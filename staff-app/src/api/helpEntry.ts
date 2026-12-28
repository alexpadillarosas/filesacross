/**
 * The entry with which this tab acts in a practice, for the Super Admin. Every call of this tab names
 * it, and the server knows which practice it is for. Another tab has its own, or none.
 */
export interface KeptHelp {
  entry: string;
  /** As the server said it last, for the time until it answers again. */
  name: string;
}

const KEY = 'practice-help';
let kept: KeptHelp | undefined;
let isRead = false;

export function keptHelp(): KeptHelp | undefined {
  if (!isRead) {
    isRead = true;
    try {
      const [entry, ...name] = sessionStorage.getItem(KEY)?.split(' ') ?? [];
      kept = entry ? { entry, name: name.join(' ') } : undefined;
    } catch {
      // Storage can be blocked. Then a reload ends it here, and the server ends it later.
    }
  }
  return kept;
}

export const helpEntry = (): string | undefined => keptHelp()?.entry;

export function keepHelp(help: KeptHelp): void {
  isRead = true;
  kept = help;
  try {
    sessionStorage.setItem(KEY, `${help.entry} ${help.name}`);
  } catch {
    // As above.
  }
}

export function forgetHelp(): void {
  isRead = true;
  kept = undefined;
  try {
    sessionStorage.removeItem(KEY);
  } catch {
    // As above.
  }
}
