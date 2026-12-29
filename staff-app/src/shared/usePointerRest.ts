import { useCallback, useEffect, useRef } from 'react';

/** So long after the last movement, nobody is about to press. */
const STILL = 1000;

/**
 * Lets something wait while a pointer moves over an element or is pressed on it, so that what
 * somebody is about to press doesn't move away.
 *
 * @param id of the element
 */
export function usePointerRest(id: string) {
  const isPressed = useRef(false);
  const last = useRef(Number.NEGATIVE_INFINITY);
  useEffect(() => {
    const closed = new AbortController();
    const listen = (name: string, then: (isInside: boolean) => void) => {
      document.addEventListener(
        name,
        ({ target }) => {
          then(target instanceof Node && document.getElementById(id)?.contains(target) === true);
        },
        { signal: closed.signal, capture: true, passive: true },
      );
    };
    listen('pointermove', (isInside) => {
      if (isInside) {
        last.current = performance.now();
      }
    });
    listen('pointerdown', (isInside) => {
      isPressed.current = isInside;
    });
    for (const end of ['pointerup', 'pointercancel']) {
      listen(end, () => {
        if (isPressed.current) {
          isPressed.current = false;
          last.current = performance.now();
        }
      });
    }
    return () => {
      closed.abort();
    };
  }, [id]);

  /** Ends at the latest after so many milliseconds, or with the signal. */
  return useCallback(async (signal: AbortSignal, longest: number) => {
    const end = performance.now() + longest;
    for (;;) {
      const now = performance.now();
      const left = isPressed.current ? STILL : last.current + STILL - now;
      if (left <= 0 || now >= end || signal.aborted) {
        return;
      }
      // At least one, because less than that can be no time at all.
      const pause = Math.ceil(Math.min(left, end - now, 200));
      await new Promise((resolve) => setTimeout(resolve, pause));
    }
  }, []);
}
