import { useLayoutEffect, useRef } from 'react';
import type { WrongSigner } from '../../api/forms';

/** Whoever must correct something goes on at the first of it. */
export function useFirstWrong(wrong: readonly WrongSigner[]) {
  const place = useRef<HTMLFormElement>(null);
  useLayoutEffect(() => {
    if (wrong.length > 0) {
      place.current
        ?.querySelector<HTMLElement>('input[aria-invalid="true"], [aria-invalid="true"] input')
        ?.focus();
    }
  }, [wrong]);
  return place;
}
