import { showMode, type Mode } from '@filesacross/ui-tokens/modes';
import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { saveMode, type StoredMode } from '../api/mode';
import { findSession, type FoundSession } from '../api/session';
import { keepMode } from './lastMode';

/** How often one press tries again when other windows were quicker. */
const MOST_TRIES = 3;

/** Nothing when the server doesn't say it. */
const whoIsNow = () =>
  findSession(AbortSignal.timeout(20_000)).then(
    (session) => session ?? 'signed-out',
    () => undefined,
  );

/**
 * Light or dark for the whole page, as the account has it. A press shows at once, and only one is
 * sent at a time: of those made meanwhile, the last one follows. When it can't be saved, the page
 * goes back to what the server has.
 */
export function useMode(checkAgain: () => void) {
  const [shown, setShown] = useState<Mode>();
  const [failed, setFailed] = useState<Mode>();
  /** The email address of whoever is signed in completely. */
  const person = useRef<string>(undefined);
  /** What the server has, as far as this page knows. */
  const stored = useRef<StoredMode>(undefined);
  /** The last press, until it is decided. */
  const wanted = useRef<Mode>(undefined);
  const sending = useRef(false);
  /** Goes up when something is sent and when it is decided. */
  const changes = useRef(0);

  // Before the browser paints, so that nobody sees the earlier one with the new words.
  useLayoutEffect(() => {
    if (shown) {
      showMode(shown);
    }
  }, [shown]);

  const store = useCallback((found: StoredMode) => {
    stored.current = found;
    keepMode(found.mode);
    if (wanted.current === undefined) {
      setShown(found.mode);
      // It was stored after all, although no answer came.
      setFailed((before) => (before === found.mode ? undefined : before));
    }
  }, []);

  /** Whoever is signed in now, if anybody. A press of somebody else counts no more. */
  const isNow = useCallback((email: string | undefined) => {
    const isOther = person.current !== email;
    if (isOther) {
      person.current = email;
      wanted.current = undefined;
      setFailed(undefined);
      setShown(stored.current?.mode);
    }
    return isOther;
  }, []);

  /**
   * Who is signed in, and with which mode. One that was asked for before a press was decided can be
   * older than that press.
   *
   * @param asked what `mark` gave before the question
   */
  const found = useCallback(
    (session: FoundSession | undefined, asked: number) => {
      const isOther = isNow(session?.email);
      if (session && (isOther || (changes.current === asked && !sending.current))) {
        store(session.mode);
      }
    },
    [isNow, store],
  );
  const mark = useCallback(() => changes.current, []);

  const send = useCallback(async () => {
    sending.current = true;
    let tries = 0;
    let before: Mode | undefined;
    while (wanted.current && stored.current && person.current) {
      const mode: Mode = wanted.current;
      const who: string = person.current;
      tries = mode === before ? tries + 1 : 1;
      before = mode;
      const answer = await saveMode(who, mode, stored.current.version).catch(() => undefined);
      // Another window was quicker, or somebody else signed in there. This press is the later one,
      // so it follows with what is there.
      const now = answer === 'mode-changed' ? await whoIsNow() : undefined;
      changes.current++;
      if (person.current !== who) {
        // This page knows it already. The answer is about somebody else.
        continue;
      }
      if (answer === 'session-changed' || now === 'signed-out' || (now && now.email !== who)) {
        isNow(undefined);
        checkAgain();
        break;
      }
      const isSaved = typeof answer === 'object';
      const isLast = wanted.current === mode;
      const isOver = isSaved || answer === undefined || !now || tries === MOST_TRIES;
      if (isLast && isOver) {
        wanted.current = undefined;
        setFailed(isSaved ? undefined : mode);
      }
      if (isSaved) {
        store(answer);
      } else if (now) {
        store(now.mode);
      } else {
        setShown(wanted.current ?? stored.current.mode);
      }
    }
    sending.current = false;
  }, [checkAgain, isNow, store]);

  const choose = useCallback(
    (mode: Mode) => {
      wanted.current = mode;
      setShown(mode);
      setFailed(undefined);
      if (!sending.current) {
        changes.current++;
        void send();
      }
    },
    [send],
  );

  const forgetFailure = useCallback(() => {
    setFailed(undefined);
  }, []);
  return { shown, hasFailed: failed !== undefined, choose, found, mark, forgetFailure };
}
