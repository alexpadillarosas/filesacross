import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { OpenMark } from '../../api/openRequests';
import type { OpenResult } from '../../api/requests';
import { heading, isFocusLost } from '../../shared/focus';

export interface Part<Row, Next, Now = OpenMark> {
  rows: Row[];
  /** Where the rest begins. Without it there is no more, and then the server can send null. */
  next?: Next | undefined;
  /** The ID of the row where somebody was before, unless they went on already. */
  back?: string | undefined;
  /** What the server says about the whole list. A later part that says nothing leaves it. */
  now?: Now | null | undefined;
}

type Refused = 'practice-suspended' | 'not-found';
type Load<Row, Next, Now> = (
  after: Next | undefined,
  signal: AbortSignal,
  /** For everything again: so many at least, or it rejects. */
  atLeast?: number,
) => Promise<Part<Row, Next, Now> | Refused | 'session-changed'>;

/** What came of asking for a part of something that somebody opened. */
export function partOf<Shown, Row, Next>(
  answer: OpenResult<Shown>,
  part: (shown: Shown) => Part<Row, Next>,
) {
  if (answer.result === 'limit') {
    // Only after longer than a session, so there is nothing useful to say about it.
    throw new Error('No useful answer');
  }
  return answer.result === 'done' ? part(answer.shown) : answer.result;
}

/** The keyboard and a screen reader go on there. */
interface Focus {
  id: string | undefined;
  isPolite?: boolean;
  /** It was there before the list was drawn again. */
  isKept?: boolean;
}

/** What was there before keeps its place, with what is known now. Nobody is there twice. */
export function together<Row extends { id: string }>(before: Row[], more: Row[]): Row[] {
  const now = new Map([...before, ...more].map((row) => [row.id, row]));
  return [...now.values()];
}

/**
 * The newest part of a list came again, and earlier ones are there already. They stay. What is newer
 * than the end of the new part and not in it is gone.
 */
export function withNewest<Row extends { id: string }, Next, Now>(
  before: Part<Row, Next, Now>,
  newest: Part<Row, Next, Now>,
): Part<Row, Next, Now> {
  const last = newest.rows.at(-1);
  const place = before.rows.findIndex((row) => row.id === last?.id);
  const earlier = place < 0 ? [] : before.rows.slice(place + 1);
  // When all is new, nobody knows what is between them, so it goes on from there.
  return newest.next === undefined || earlier.length === 0
    ? newest
    : { ...newest, rows: [...newest.rows, ...earlier], next: before.next };
}

/**
 * A long list that the server gives in parts.
 *
 * @param load always the same function for the same list
 * @param start the first part, when it is there already. Otherwise it is loaded
 * @param hasOwnLimit whether each question ends by itself, because it can wait before it is sent
 */
export function useParts<Row extends { id: string }, Next, Now = OpenMark>(
  load: Load<Row, Next, Now>,
  onSessionChanged: () => void,
  start?: Part<Row, Next, Now>,
  hasOwnLimit = false,
) {
  const [part, setPart] = useState(start);
  const [problem, setProblem] = useState<Refused | 'failed'>();
  const [busy, setBusy] = useState(false);
  /** A new one each time, also for the same place. */
  const [focus, setFocus] = useState<Focus>();
  const closed = useRef<AbortController>(undefined);
  /** Somebody waits for a part. */
  const isAsking = useRef(false);
  const refreshing = useRef<AbortController>(undefined);

  const ask = useCallback(
    async (closing: AbortSignal, before?: Part<Row, Next, Now>, isPressed = false) => {
      // Its answer would put back what this one goes on from.
      refreshing.current?.abort();
      isAsking.current = true;
      const signal = hasOwnLimit
        ? closing
        : AbortSignal.any([closing, AbortSignal.timeout(20_000)]);
      const answer = await load(before?.next, signal).catch(() => 'failed' as const);
      if (closing.aborted) {
        return;
      }
      isAsking.current = false;
      setBusy(false);
      if (typeof answer === 'string') {
        if (!before) {
          // What another question found is no answer to this one.
          setPart(undefined);
        }
        // When the same person is still there, they can try again.
        setProblem(answer === 'session-changed' ? 'failed' : answer);
        if (answer === 'session-changed') {
          onSessionChanged();
        } else if (isPressed && answer !== 'failed') {
          // The button is gone.
          setFocus({ id: undefined });
        }
        return;
      }
      setProblem(undefined);
      if (before) {
        // The newest ones can have come again meanwhile.
        setPart((is = before) =>
          is.next === before.next
            ? { rows: together(is.rows, answer.rows), next: answer.next, now: answer.now ?? is.now }
            : is,
        );
        const rows = together(before.rows, answer.rows);
        // When all of them were there already, the last one, because the button can be gone.
        setFocus({ id: (rows[before.rows.length] ?? rows.at(-1))?.id });
      } else {
        setPart(answer);
        if (isPressed) {
          setFocus({ id: answer.rows[0]?.id });
        } else if (answer.back) {
          setFocus({ id: answer.back, isPolite: true });
        }
      }
    },
    [load, onSessionChanged, hasOwnLimit],
  );

  const hasStart = start !== undefined;
  useEffect(() => {
    const closing = new AbortController();
    closed.current = closing;
    async function begin() {
      if (!hasStart) {
        await ask(closing.signal);
      }
    }
    void begin();
    return () => {
      closing.abort();
    };
  }, [ask, hasStart]);

  useLayoutEffect(() => {
    if (!focus) {
      return;
    }
    const row = focus.id === undefined ? null : document.getElementById(focus.id);
    const now = document.activeElement;
    if (focus.isKept) {
      if (isFocusLost()) {
        (row ?? heading())?.focus({ preventScroll: true });
      }
      return;
    }
    if (!focus.isPolite) {
      (row ?? heading())?.focus();
    } else if (now === heading() || isFocusLost()) {
      row?.focus();
    }
  }, [focus]);

  /** The next part, or the first one again after a problem. */
  const more = () => {
    if (closed.current) {
      setBusy(true);
      void ask(closed.current.signal, part, true);
    }
  };

  /** The newest part came again in another answer. */
  const renew = useCallback((newest: Part<Row, Next, Now>) => {
    setPart((is) => (is ? withNewest(is, newest) : newest));
  }, []);

  /** Nothing of the practice stays on the screen. */
  const clear = useCallback((why: Refused | 'session-changed') => {
    setPart(undefined);
    setProblem(why === 'session-changed' ? 'failed' : why);
  }, []);

  const count = part?.rows.length ?? 0;
  /**
   * Asks for everything that is there again, because something changed. Gives what shows it, and says
   * whether it did: when somebody pressed something meanwhile, that comes first. Rejects when any part
   * had no answer: then everything stays as it is. The keyboard stays where it is.
   */
  const refresh = useCallback(
    async (signal: AbortSignal): Promise<(() => boolean) | undefined> => {
      const page = closed.current;
      if (isAsking.current || !page) {
        return undefined;
      }
      const own = new AbortController();
      refreshing.current = own;
      const newer = AbortSignal.any([own.signal, page.signal]);
      const answer = await load(undefined, AbortSignal.any([signal, newer]), count).catch(
        (error: unknown) => {
          if (newer.aborted) {
            return undefined;
          }
          throw error;
        },
      );
      if (newer.aborted || answer === undefined) {
        return undefined;
      }
      signal.throwIfAborted();
      return () => {
        if (newer.aborted) {
          return false;
        }
        if (typeof answer === 'string') {
          clear(answer);
          onSessionChanged();
          return false;
        }
        const focused = document.activeElement;
        const { rows, next, now } = answer;
        setProblem(undefined);
        setPart({ rows, next, now });
        if (!isFocusLost()) {
          // Its own row, or the last one after the button for more.
          setFocus({ id: focused?.closest('li') ? focused.id : rows.at(-1)?.id, isKept: true });
        }
        return true;
      };
    },
    [load, onSessionChanged, clear, count],
  );
  return {
    now: part?.now ?? undefined,
    refresh,
    renew,
    clear,
    rows: part?.rows,
    hasMore: Boolean(part?.next),
    problem,
    busy,
    more,
  };
}
