import { useCallback, useEffect, useRef, useState } from 'react';
import { forgetHelp, keepHelp, keptHelp } from '../api/helpEntry';
import { goOnHelping, stopHelping } from '../api/practiceHelp';
import type { FoundSession } from '../api/session';

export interface Help {
  entry: string;
  /** Of the practice. */
  name: string;
  /** Its ID, as soon as the server has said it. */
  practice?: string;
  /** Whether FilesAcross has suspended it. */
  isSuspended?: boolean;
  /**
   * "kept" when it ended although somebody is here, for example in a copy of this tab: the page stays,
   * so that nothing typed is lost before the person has read it. With "over", everything is hidden.
   */
  state: 'acting' | 'kept' | 'over';
}

/** What became of "Leave". It belongs to one entry, so the next one begins without it. */
interface Leaving {
  entry: string;
  state: 'asking' | 'failed';
}

/** So often at most, the server hears that somebody is there. */
const BETWEEN = 60_000;
/** Not "scroll", because the page also scrolls by itself. */
const ACTIVITIES = ['pointerdown', 'keydown', 'wheel', 'touchmove'] as const;

const start = (): Help | undefined => {
  const kept = keptHelp();
  return kept && { ...kept, state: 'acting' };
};

/**
 * Whether the Super Admin acts in a practice in this tab. Only the server says so. By the clock of
 * this computer, everything is hidden at the end, also without the server.
 *
 * @param checkAgain hides everything until the server has said who is signed in
 * @param askNow the same, but the page stays as it is until then
 */
export function useHelp(checkAgain: () => void, askNow: () => void) {
  const [help, setHelp] = useState(start);
  const [endAt, setEndAt] = useState<number>();
  /** Here and not in the bar, so that it stays whatever is drawn meanwhile. */
  const [leaving, setLeaving] = useState<Leaving>();
  /** The entry whose end the server is asked for. Known at once, also before anything is drawn. */
  const asking = useRef<string>(undefined);
  /** When a call of the page was refused, and nobody knows yet why. */
  const refusedAt = useRef<number>(undefined);

  /**
   * What an answer about the session says.
   *
   * @param asked when it was asked for
   */
  const found = useCallback(
    (session: FoundSession | undefined, asked: number) => {
      const kept = keptHelp();
      // What was asked before the refusal can't explain it.
      const refused = refusedAt.current !== undefined && asked >= refusedAt.current;
      if (refused || !session) {
        refusedAt.current = undefined;
      }
      if (!kept || !session?.isSuperAdmin || session.state !== 'signed-in') {
        // Whoever is or signs in here now has nothing to do with it, and doesn't see the name.
        forgetHelp();
        setHelp(undefined);
        setEndAt(undefined);
        return;
      }
      const { helped, helpEnded } = session;
      if (helped) {
        const { practice, name, suspended: isSuspended } = helped;
        if (name !== kept.name) {
          keepHelp({ entry: kept.entry, name });
        }
        setHelp((before) =>
          before?.state === 'acting' &&
          before.practice === practice &&
          before.name === name &&
          before.isSuspended === isSuspended
            ? before
            : { entry: kept.entry, name, practice, isSuspended, state: 'acting' },
        );
        setEndAt(asked + helped.endsInSeconds * 1000);
        if (refused) {
          checkAgain();
        }
        return;
      }
      if (!helpEnded) {
        // That question named no entry, so its answer says nothing about this one.
        return;
      }
      setHelp((before) => ({
        ...(before ?? kept),
        state: before?.practice && before.state !== 'over' ? 'kept' : 'over',
      }));
    },
    [checkAgain],
  );

  // A short step each time, because a computer that slept would be late with a long one.
  useEffect(() => {
    if (endAt === undefined) {
      return;
    }
    const clock = setInterval(() => {
      if (Date.now() >= endAt) {
        setEndAt(undefined);
        setHelp((before) => before && { ...before, state: 'over' });
        // Perhaps somebody went on in a copy of this tab.
        checkAgain();
      }
    }, 1000);
    return () => {
      clearInterval(clock);
    };
  }, [endAt, checkAgain]);

  const isActing = help?.state === 'acting';
  useEffect(() => {
    if (!isActing) {
      return;
    }
    let toldAt = 0;
    let later: ReturnType<typeof setTimeout> | undefined;
    const tell = () => {
      later = undefined;
      toldAt = Date.now();
      void goOnHelping();
    };
    // The last one of a minute counts too, so that nobody loses the rest of it.
    const onActivity = () => {
      later ??= setTimeout(tell, Math.max(0, toldAt + BETWEEN - Date.now()));
    };
    for (const activity of ACTIVITIES) {
      document.addEventListener(activity, onActivity, { capture: true, passive: true });
    }
    return () => {
      clearTimeout(later);
      for (const activity of ACTIVITIES) {
        document.removeEventListener(activity, onActivity, { capture: true });
      }
    };
  }, [isActing]);

  /** This tab begins to act in a practice. */
  const begin = useCallback(
    (entry: string, name: string) => {
      keepHelp({ entry, name });
      setHelp({ entry, name, state: 'acting' });
      checkAgain();
    },
    [checkAgain],
  );
  /** After "Leave", or once somebody has read that it is over. */
  const forget = useCallback(() => {
    forgetHelp();
    setHelp(undefined);
    setEndAt(undefined);
    checkAgain();
  }, [checkAgain]);
  /**
   * Asks the server to end it, never twice at once.
   *
   * @return whether this tab has left. Not when it acts in another practice by now
   */
  const leave = useCallback(async () => {
    const entry = keptHelp()?.entry;
    if (entry === undefined || asking.current === entry) {
      return false;
    }
    asking.current = entry;
    setLeaving({ entry, state: 'asking' });
    let isOver = false;
    try {
      await stopHelping();
      isOver = true;
    } catch {
      // The bar says so.
    }
    if (asking.current === entry) {
      asking.current = undefined;
      setLeaving(isOver ? undefined : { entry, state: 'failed' });
    }
    if (!isOver || keptHelp()?.entry !== entry) {
      return false;
    }
    forget();
    return true;
  }, [forget]);
  /** A call was refused as if somebody else were signed in. What was typed stays until it is known. */
  const refused = useCallback(() => {
    refusedAt.current = Date.now();
    askNow();
  }, [askNow]);
  /** Another page is opened. With "kept", only the one before had something to keep. */
  const leftPage = useCallback(() => {
    setHelp((before) => (before?.state === 'kept' ? { ...before, state: 'over' } : before));
  }, []);
  const leavingNow = leaving?.entry === help?.entry ? leaving?.state : undefined;
  return { help, leaving: leavingNow, found, begin, leave, forget, refused, leftPage };
}
