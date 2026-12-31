import { useContext, useEffect, useRef } from 'react';
import { Updates } from './updates';
import { pauseAfter } from './useRepeatedly';

/** In seconds. */
const PAUSE = 15;

/**
 * Tries something once more that had no answer, by the rules of {@link useRepeatedly}: not while it is
 * stopped, not in a tab that nobody sees, and with longer pauses each time. "Check now" tries at once.
 *
 * @param isMissing whether an answer is missing, also while the next try goes on
 * @param isTrying whether one goes on now
 * @param again always the same function
 */
export function useRetry(isMissing: boolean, isTrying: boolean, again: () => void): void {
  const { isPaused, checks } = useContext(Updates);
  const failures = useRef(0);
  useEffect(() => {
    if (!isMissing) {
      failures.current = 0;
    }
  }, [isMissing]);
  const mustTry = isMissing && !isTrying;
  useEffect(() => {
    if (mustTry) {
      failures.current++;
    }
  }, [mustTry]);
  useEffect(() => {
    if (!mustTry || isPaused) {
      return;
    }
    const goWhenSeen = () => {
      if (document.visibilityState === 'visible') {
        again();
      }
    };
    const timer = setTimeout(goWhenSeen, pauseAfter(failures.current, PAUSE) * 1000);
    document.addEventListener('visibilitychange', goWhenSeen);
    return () => {
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', goWhenSeen);
    };
  }, [mustTry, isPaused, again]);
  const seen = useRef(checks);
  useEffect(() => {
    if (seen.current !== checks) {
      seen.current = checks;
      if (mustTry) {
        again();
      }
    }
  }, [checks, mustTry, again]);
}
