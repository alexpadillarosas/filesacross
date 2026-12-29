import { useEffect, useState } from 'react';
import { isFocusLost } from './focus';

/**
 * The Map needs this much, 900 pixels with letters of the usual size. Less is a phone, a small tablet,
 * a laptop at 200% zoom (D-38), or somebody whose browser has larger letters.
 */
const WIDE = '(min-width: 56.25em)';

interface Width {
  isWide: boolean;
  /** The Request that had the keyboard when this changed. */
  from?: string | undefined;
  /** So did anything on the page. */
  hadFocus?: boolean;
}

export function useIsWide(): Width {
  const [width, setWidth] = useState<Width>(() => ({ isWide: matchMedia(WIDE).matches }));
  useEffect(() => {
    const query = matchMedia(WIDE);
    const changed = () => {
      // Before anything else is drawn, because the element is gone then.
      const row = document.activeElement?.closest<HTMLElement>('[data-request]');
      setWidth({ isWide: query.matches, from: row?.dataset.request, hadFocus: !isFocusLost() });
    };
    query.addEventListener('change', changed);
    return () => {
      query.removeEventListener('change', changed);
    };
  }, []);
  return width;
}
