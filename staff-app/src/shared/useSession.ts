import { useCallback, useEffect, useRef, useState } from 'react';
import { findSession, type FoundSession } from '../api/session';
import { isSystemRunning } from '../api/status';
import { useHelp } from './useHelp';
import { useMode } from './useMode';
import { usePalette } from './usePalette';

/** "new-app" and "save-codes" are steps that a sign-in still misses. */
export type Session = 'checking' | 'signed-in' | 'new-app' | 'save-codes' | 'signed-out';
/** Moments by the clock of this computer. */
interface Times {
  warnAt: number;
  endAt: number;
}
interface Answer {
  session: Session;
  isSuperAdmin?: boolean;
  isPracticeAdmin?: boolean;
  email?: string | undefined;
  practice?: string | undefined;
  timeZone?: string | undefined;
  times?: Times;
  /** As the server said it. */
  found?: FoundSession;
}
type Question = (signal: AbortSignal) => Promise<Answer>;

const LONGEST_WAIT = 4000;
const PAUSE = 3000;
/** Answers take a little longer or shorter each time. That isn't another end. */
const SAME = 5000;

const whoIsSignedIn: Question = async (signal) => {
  const asked = Date.now();
  const found = await findSession(signal);
  return found === undefined
    ? { session: 'signed-out' }
    : {
        // In its last second it is over before anybody could use it.
        session: found.endsInSeconds < 1 ? 'checking' : found.state,
        isSuperAdmin: found.isSuperAdmin,
        isPracticeAdmin: found.isPracticeAdmin,
        email: found.email,
        practice: found.practice,
        timeZone: found.timeZone,
        times: {
          warnAt: asked + found.warnInSeconds * 1000,
          endAt: asked + found.endsInSeconds * 1000,
        },
        found,
      };
};

const stillRunning: Question = async (signal) => {
  if (!(await isSystemRunning(signal))) {
    throw new Error('The system is not running');
  }
  return { session: 'signed-out' };
};

const isSame = (one: Times | undefined, other: Times | undefined) =>
  one !== undefined &&
  other !== undefined &&
  Math.abs(one.endAt - other.endAt) < SAME &&
  Math.abs(one.warnAt - other.warnAt) < SAME;

/**
 * Asks the server again and again. So every tab notices within 10 seconds that the session has ended,
 * that the server has a problem, and that the problem is over. At the end by the clock of this
 * computer everything private is hidden, also without the server. Only the server says whether the
 * session has really ended, because that clock can jump.
 */
export function useSession() {
  const [session, setSession] = useState<Session>('checking');
  const [isSuperAdmin, setSuperAdmin] = useState(false);
  const [isPracticeAdmin, setPracticeAdmin] = useState(false);
  const [email, setEmail] = useState<string>();
  const [practice, setPractice] = useState<string>();
  const [isSuspended, setSuspended] = useState(false);
  const [areNewRequestsStopped, setNewRequestsStopped] = useState(false);
  const [timeZone, setTimeZone] = useState<string>();
  const zoneChanges = useRef(0);
  const [problem, setProblem] = useState(false);
  const [times, setTimes] = useState<Times>();
  const [warned, setWarned] = useState(false);
  const askNow = useRef<() => void>(undefined);

  /**
   * Goes up when this page itself knows something newer than any question on its way. The state starts
   * the questions again, and the other one is there at once, also before the page is drawn again.
   */
  const changes = useRef(0);
  const [round, setRound] = useState(0);
  const change = useCallback((to: Session) => {
    changes.current++;
    setRound(changes.current);
    setSession(to);
  }, []);

  /** Something changed. Until the server has said what, nothing private is shown. */
  const checkAgain = useCallback(() => {
    change('checking');
  }, [change]);
  const askAgain = useCallback(() => {
    askNow.current?.();
  }, []);
  const help = useHelp(checkAgain, askAgain);
  const { found: helpFound } = help;
  const mode = useMode(checkAgain);
  const { found: modeFound, mark: markMode } = mode;
  const palette = usePalette(checkAgain);
  const { found: paletteFound, mark: markPalette, forget: forgetPalette } = palette;

  useEffect(() => {
    const closed = new AbortController();
    let next: ReturnType<typeof setTimeout> | undefined;
    let questions = 0;
    /** Of the newest question with an answer. */
    let answered = 0;

    async function ask(question: Question) {
      const number = ++questions;
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(LONGEST_WAIT)]);
      const changesBefore = changes.current;
      const zonesBefore = zoneChanges.current;
      const modeAsked = markMode();
      const paletteAsked = markPalette();
      const asked = Date.now();
      const answer = await question(signal).catch(() => undefined);
      // An older answer could undo what happened since, such as a sign-in. What was asked earlier can
      // also be answered later than the next question.
      if (closed.signal.aborted || changes.current !== changesBefore || number < answered) {
        return;
      }
      setProblem(answer === undefined);
      if (answer !== undefined) {
        answered = number;
        setSession(answer.session);
        setSuperAdmin(answer.isSuperAdmin === true);
        setPracticeAdmin(answer.isPracticeAdmin === true);
        setEmail(answer.email);
        setPractice(answer.practice);
        setSuspended(answer.found?.isSuspended === true);
        setNewRequestsStopped(answer.found?.areNewRequestsStopped === true);
        modeFound(answer.found, modeAsked);
        if (answer.found && answer.times) {
          paletteFound(answer.found, paletteAsked, answer.times.endAt);
        } else if (question === whoIsSignedIn) {
          forgetPalette();
        }
        // An answer can be older than what was saved meanwhile.
        if (zoneChanges.current === zonesBefore) {
          setTimeZone(answer.timeZone);
        }
        setTimes((before) => (isSame(before, answer.times) ? before : answer.times));
        setWarned(answer.times !== undefined && Date.now() >= answer.times.warnAt);
        if (question === whoIsSignedIn) {
          helpFound(answer.found, asked);
        }
      }
      clearTimeout(next);
      next = setTimeout(() => void ask(usual), PAUSE);
    }
    // Without a session there is nothing to ask about it, only whether a sign-in could work.
    const usual = session === 'signed-out' ? stillRunning : whoIsSignedIn;
    void ask(usual);

    askNow.current = () => void ask(whoIsSignedIn);
    // Perhaps somebody signed in or out in another tab.
    const onReturn = () => {
      if (document.visibilityState === 'visible') {
        void ask(whoIsSignedIn);
      }
    };
    // The browser's Back button can bring a whole page back as it was, also after a sign-out.
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) {
        forgetPalette();
        checkAgain();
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
  }, [
    session,
    round,
    checkAgain,
    helpFound,
    modeFound,
    markMode,
    paletteFound,
    markPalette,
    forgetPalette,
  ]);

  // A short step each time, because a computer that slept would be late with a long one.
  useEffect(() => {
    if (!times) {
      return;
    }
    const clock = setInterval(() => {
      const now = Date.now();
      setWarned(now >= times.warnAt);
      if (now >= times.endAt) {
        forgetPalette();
        setTimes(undefined);
        checkAgain();
      }
    }, 1000);
    return () => {
      clearInterval(clock);
    };
  }, [times, checkAgain, forgetPalette]);

  const signedOut = useCallback(() => {
    forgetPalette();
    setTimes(undefined);
    helpFound(undefined, 0);
    change('signed-out');
  }, [change, forgetPalette, helpFound]);
  /** Saved on this page, so there is no need to wait for the next answer. */
  const changeTimeZone = useCallback((zone: string | undefined) => {
    zoneChanges.current++;
    setTimeZone(zone);
  }, []);
  const endsAt = warned && times ? new Date(times.endAt) : undefined;
  return {
    session,
    isSuperAdmin,
    isPracticeAdmin,
    email,
    practice,
    isSuspended,
    areNewRequestsStopped,
    timeZone,
    help,
    mode,
    palette,
    problem,
    endsAt,
    checkAgain,
    /** As checkAgain, but the page stays as it is until the answer comes. */
    askNow: askAgain,
    signedOut,
    changeTimeZone,
  };
}
