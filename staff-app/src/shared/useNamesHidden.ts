import { useSyncExternalStore } from 'react';

/** On this computer, for whoever uses it. Only the choice is kept, and nothing about anybody. */
const KEY = 'hide-names';

/** A choice that couldn't be kept. It counts until the page is loaded again. */
let unkept: boolean | undefined;
const listeners = new Set<() => void>();

function areHidden(): boolean {
  if (unkept !== undefined) {
    return unkept;
  }
  try {
    return localStorage.getItem(KEY) !== null;
  } catch {
    return false;
  }
}

function hide(isHidden: boolean): void {
  try {
    if (isHidden) {
      localStorage.setItem(KEY, 'yes');
    } else {
      localStorage.removeItem(KEY);
    }
    unkept = undefined;
  } catch {
    unkept = isHidden;
  }
  for (const changed of listeners) {
    changed();
  }
}

function listen(changed: () => void) {
  listeners.add(changed);
  // Another tab that shows names hides them too.
  const elsewhere = ({ key }: StorageEvent) => {
    // Without a key, everything was removed.
    if (key === KEY || key === null) {
      unkept = undefined;
      changed();
    }
  };
  window.addEventListener('storage', elsewhere);
  return () => {
    listeners.delete(changed);
    window.removeEventListener('storage', elsewhere);
  };
}

/** Whether lists of Requests show References in place of the names of Patients. */
export function useNamesHidden() {
  return { areHidden: useSyncExternalStore(listen, areHidden), hide };
}
