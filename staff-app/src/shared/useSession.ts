import { useCallback, useEffect, useState } from 'react';
import { isSignedIn } from '../api/session';
import { isSystemRunning } from '../api/status';

export type Session = 'checking' | 'signed-in' | 'signed-out';
type Question = (signal: AbortSignal) => Promise<Session>;

const LONGEST_WAIT = 4000;
const PAUSE = 3000;

const whoIsSignedIn: Question = async (signal) =>
  (await isSignedIn(signal)) ? 'signed-in' : 'signed-out';

const stillRunning: Question = async (signal) => {
  if (!(await isSystemRunning(signal))) {
    throw new Error('The system is not running');
  }
  return 'signed-out';
};

/**
 * Asks the server again and again. So every tab notices within 10 seconds that the session has ended,
 * that the server has a problem, and that the problem is over.
 */
export function useSession() {
  const [session, setSession] = useState<Session>('checking');
  const [problem, setProblem] = useState(false);

  useEffect(() => {
    const closed = new AbortController();
    let next: ReturnType<typeof setTimeout> | undefined;

    async function ask(question: Question) {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(LONGEST_WAIT)]);
      const answer = await question(signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      setProblem(answer === undefined);
      if (answer !== undefined) {
        setSession(answer);
      }
      clearTimeout(next);
      next = setTimeout(() => void ask(usual), PAUSE);
    }
    // Without a session there is nothing to ask about it, only whether a sign-in could work.
    const usual = session === 'signed-out' ? stillRunning : whoIsSignedIn;
    void ask(usual);

    // Perhaps somebody signed in or out in another tab.
    const onReturn = () => {
      if (document.visibilityState === 'visible') {
        void ask(whoIsSignedIn);
      }
    };
    // The browser's Back button can bring a whole page back as it was, also after a sign-out.
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) {
        setSession('checking');
      }
    };
    document.addEventListener('visibilitychange', onReturn);
    window.addEventListener('pageshow', onShow);
    return () => {
      closed.abort();
      clearTimeout(next);
      document.removeEventListener('visibilitychange', onReturn);
      window.removeEventListener('pageshow', onShow);
    };
  }, [session]);

  const signedIn = useCallback(() => {
    setSession('signed-in');
  }, []);
  const signedOut = useCallback(() => {
    setSession('signed-out');
  }, []);
  return { session, problem, signedIn, signedOut };
}
