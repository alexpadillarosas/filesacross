import { useEffect, useState } from 'react';
import type { OpenedRequest } from '../../api/requests';
import type { Reload } from './WhoSigned';

/** Until the page asks again, once the seconds are over. */
const PAUSE = 2_000;
/** After a question without an answer. */
const LONGER_PAUSE = 5_000;
/** How often it asks whether the email has left, too. That can take long, and nobody waits for it. */
const MOST = 5;
/** Between two looks at the clock. When more went by, the computer slept. */
const STEP = 200;
const SLEPT = 5_000;

/**
 * Counts the seconds in which a sending can be undone, and then asks again until it has left or was
 * stopped. When somebody looks at the page again, or the computer slept, it asks at once.
 *
 * @param onChanged asks for the Request again
 * @returns the seconds that are left, 0 once it is leaving, and nothing when nobody pressed "Send"
 */
export function useLeaving(
  { sending, sent }: OpenedRequest,
  reload: Reload,
  onChanged: () => void,
): number | undefined {
  const pending = sending?.pending;
  const [left, setLeft] = useState<{ of: typeof pending; seconds: number }>();
  /** It left while this page was open. */
  const [saw, setSaw] = useState(false);
  const [asked, setAsked] = useState(0);
  if (pending && (!saw || asked > 0)) {
    setSaw(true);
    setAsked(0);
  }

  useEffect(() => {
    if (!pending) {
      return;
    }
    const start = performance.now();
    const startOfDay = Date.now();
    let before = startOfDay;
    const count = () => {
      const now = Date.now();
      if (now - before > SLEPT) {
        onChanged();
      }
      before = now;
      // The first clock can stand still while the computer sleeps, and somebody can set the other one.
      const gone = Math.max(performance.now() - start, now - startOfDay);
      const seconds = Math.max(0, Math.ceil((pending.millisecondsLeft - gone) / 1000));
      setLeft((last) =>
        last?.of === pending && last.seconds === seconds ? last : { of: pending, seconds },
      );
    };
    const timer = setInterval(count, STEP);
    const onLook = () => {
      if (document.visibilityState === 'visible') {
        before = Date.now();
        onChanged();
      }
    };
    document.addEventListener('visibilitychange', onLook);
    window.addEventListener('pageshow', onLook);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', onLook);
      window.removeEventListener('pageshow', onLook);
    };
  }, [pending, onChanged]);

  const seconds = pending
    ? left?.of === pending
      ? left.seconds
      : Math.ceil(pending.millisecondsLeft / 1000)
    : undefined;
  const isEmailWaiting = saw && sent?.emailState === 'NOT_SENT' && asked < MOST;
  const mustAsk = seconds === 0 || isEmailWaiting;
  useEffect(() => {
    if (!mustAsk || reload === 'loading') {
      return;
    }
    const timer = setTimeout(
      () => {
        if (isEmailWaiting) {
          setAsked((before) => before + 1);
        }
        onChanged();
      },
      reload === 'failed' ? LONGER_PAUSE : PAUSE,
    );
    return () => {
      clearTimeout(timer);
    };
  }, [mustAsk, isEmailWaiting, reload, onChanged]);
  return seconds;
}
