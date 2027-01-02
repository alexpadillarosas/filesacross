import { useEffect, useRef, useState } from 'react';
import { isActive, keepSearch, keptSearch, NO_SEARCH, type Search } from './keptSearch';

/** So that not every letter asks the server. */
const PAUSE = 300;

/**
 * The words and statuses that somebody chose. They stand outside of the list and of the Map, because
 * both use the same ones.
 */
export function useSearch(practice: string, email: string) {
  const [now, setNow] = useState(() => keptSearch(practice, email));
  /** What the server is asked, a moment later. Undefined when there is nothing to look for. */
  const [asked, setAsked] = useState(() => (isActive(now) ? now : undefined));
  const pause = useRef<ReturnType<typeof setTimeout>>(undefined);
  useEffect(
    () => () => {
      clearTimeout(pause.current);
    },
    [],
  );
  const change = (search: Search) => {
    clearTimeout(pause.current);
    setNow(search);
    keepSearch(practice, email, search);
    if (isActive(search)) {
      pause.current = setTimeout(() => {
        setAsked(search);
      }, PAUSE);
    } else {
      setAsked(undefined);
    }
  };
  return {
    now,
    asked,
    change,
    clear: () => {
      change(NO_SEARCH);
    },
  };
}
