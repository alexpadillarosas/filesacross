import { useCallback, useRef, useState } from 'react';
import type { SaveResult, Stored } from '../api/ownChoice';
import { findSession, type FoundSession } from '../api/session';

/** How often one press tries again when other windows were quicker. */
const MOST_TRIES = 3;

/** Nothing when the server doesn't say it. */
const whoIsNow = () =>
  findSession(AbortSignal.timeout(20_000)).then(
    (session) => session ?? 'signed-out',
    () => undefined,
  );

/** The same object each time, because the functions of the hook depend on it. */
export interface Kind<T extends string, S extends Stored<T>> {
  of: (session: FoundSession) => S;
  /** Rejects when the server didn't decide. */
  save: (email: string, value: T, version: number) => Promise<SaveResult<S>>;
  /** After every answer that counts, also while a newer press waits. */
  onStored: (found: S) => void;
}

/**
 * Something that everybody chooses for their own screens, as the account has it. A press shows at
 * once, and only one is sent at a time: of those made meanwhile, the last one follows. When it can't
 * be saved, the page goes back to what the server has.
 */
export function useOwnChoice<T extends string, S extends Stored<T>>(
  { of, save, onStored }: Kind<T, S>,
  checkAgain: () => void,
) {
  const [shown, setShown] = useState<T>();
  const [failed, setFailed] = useState<T>();
  /** The same as `stored`, for the screen. */
  const [known, setKnown] = useState<S>();
  /** The email address of whoever is signed in completely. */
  const person = useRef<string>(undefined);
  /** What the server has, as far as this page knows. */
  const stored = useRef<S>(undefined);
  /** The last press, until it is decided. */
  const wanted = useRef<T>(undefined);
  const sending = useRef(false);
  /** Goes up when something is sent and when it is decided. */
  const changes = useRef(0);

  const store = useCallback(
    (found: S) => {
      stored.current = found;
      setKnown(found);
      onStored(found);
      if (wanted.current === undefined) {
        setShown(found.value);
        // It was stored after all, although no answer came.
        setFailed((before) => (before === found.value ? undefined : before));
      }
    },
    [onStored],
  );

  /** Whoever is signed in now, if anybody. A press of somebody else counts no more. */
  const isNow = useCallback((email: string | undefined) => {
    const isOther = person.current !== email;
    if (isOther) {
      person.current = email;
      wanted.current = undefined;
      setFailed(undefined);
      setShown(stored.current?.value);
    }
    return isOther;
  }, []);

  /**
   * Who is signed in, and with which choice. One that was asked for before a press was decided can
   * be older than that press. useSession leaves out what was asked for before an answer it has.
   *
   * @param asked what `mark` gave before the question
   */
  const found = useCallback(
    (session: FoundSession | undefined, asked: number) => {
      const isOther = isNow(session?.email);
      if (!session) {
        return;
      }
      // Without an address a sign-in still misses a step. Then nobody here can have pressed anything,
      // and what is still being sent is of the person before.
      const isUnfinished = session.email === undefined;
      if (isOther || isUnfinished || (changes.current === asked && !sending.current)) {
        store(of(session));
      }
    },
    [isNow, of, store],
  );
  const mark = useCallback(() => changes.current, []);

  const send = useCallback(async () => {
    sending.current = true;
    let tries = 0;
    let before: T | undefined;
    while (wanted.current && stored.current && person.current) {
      const value: T = wanted.current;
      const who: string = person.current;
      tries = value === before ? tries + 1 : 1;
      before = value;
      const answer = await save(who, value, stored.current.version).catch(() => undefined);
      // Another window was quicker, or somebody else signed in there. This press is the later one,
      // so it follows with what is there.
      const now = answer === 'changed' ? await whoIsNow() : undefined;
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
      const isLast = wanted.current === value;
      const isOver = isSaved || answer === undefined || !now || tries === MOST_TRIES;
      if (isLast && isOver) {
        wanted.current = undefined;
        setFailed(isSaved ? undefined : value);
      }
      if (isSaved) {
        store(answer);
      } else if (now) {
        store(of(now));
      } else {
        setShown(wanted.current ?? stored.current.value);
      }
    }
    sending.current = false;
  }, [checkAgain, isNow, of, save, store]);

  const choose = useCallback(
    (value: T) => {
      wanted.current = value;
      setShown(value);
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
  /** Nobody is signed in here any more, so nothing of the last person may stay. */
  const forget = useCallback(() => {
    person.current = undefined;
    stored.current = undefined;
    wanted.current = undefined;
    setShown(undefined);
    setKnown(undefined);
    setFailed(undefined);
  }, []);
  return {
    ...{ shown, known, hasFailed: failed !== undefined },
    ...{ choose, found, mark, forget, forgetFailure },
  };
}
