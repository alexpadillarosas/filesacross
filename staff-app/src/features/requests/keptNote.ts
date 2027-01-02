/**
 * Notes that somebody began and didn't save, for when the box is there again: after another page, or
 * after signing in again. Only in the memory of this page, and only for the same person.
 */
export interface Press {
  /** Sent with this text each time, so that it is saved once. */
  id: string;
  /** It may be saved already, because no answer said whether it is. */
  isUnclear: boolean;
}

export interface KeptNote {
  text: string;
  /** For each text without the blanks around it, also after a change that is taken back. */
  presses: Map<string, Press>;
  /** The last try has no answer that says whether it is saved. */
  isUnclear: boolean;
  /** Why it wasn't saved, only when the session was the reason. */
  refused: 'session-changed' | 'failed' | undefined;
}

/** Of one person in one practice. */
let owner: string | undefined;
const kept = new Map<string, KeptNote>();

const ownerOf = (practice: string, person: string) => `${practice} ${person}`;

/** Whoever is signed in now. What anybody else wrote is forgotten. */
export function keepNotesOnlyOf(practice: string | undefined, person: string): void {
  const now = ownerOf(practice ?? '', person);
  if (owner !== now) {
    kept.clear();
    owner = now;
  }
}

/** Without a text there is nothing to keep. */
export function keepNote(practice: string, person: string, request: string, note: KeptNote): void {
  if (owner !== ownerOf(practice, person)) {
    // An answer that comes after somebody else signed in.
    return;
  }
  if (note.text === '') {
    kept.delete(request);
  } else {
    kept.set(request, note);
  }
}

export const keptNote = (practice: string, person: string, request: string) =>
  owner === ownerOf(practice, person) ? kept.get(request) : undefined;

export function forgetNote(practice: string, person: string, request: string): void {
  if (owner === ownerOf(practice, person)) {
    kept.delete(request);
  }
}

/** Somebody signed out. */
export function forgetNotes(): void {
  kept.clear();
}
