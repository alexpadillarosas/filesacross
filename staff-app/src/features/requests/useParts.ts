import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { OpenResult } from '../../api/requests';

export interface Part<Row, Next> {
  rows: Row[];
  /** Where the rest begins. Without it there is no more, and then the server can send null. */
  next?: Next | undefined;
  /** The ID of the row where somebody was before, unless they went on already. */
  back?: string | undefined;
}

type Refused = 'practice-suspended' | 'not-found';
type Load<Row, Next> = (
  after: Next | undefined,
  signal: AbortSignal,
) => Promise<Part<Row, Next> | Refused | 'session-changed'>;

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
}

/** What was there before keeps its place, with what is known now. Nobody is there twice. */
export function together<Row extends { id: string }>(before: Row[], more: Row[]): Row[] {
  const now = new Map([...before, ...more].map((row) => [row.id, row]));
  return [...now.values()];
}

/**
 * A long list that the server gives in parts.
 *
 * @param load always the same function for the same list
 * @param start the first part, when it is there already. Otherwise it is loaded
 */
export function useParts<Row extends { id: string }, Next>(
  load: Load<Row, Next>,
  onSessionChanged: () => void,
  start?: Part<Row, Next>,
) {
  const [part, setPart] = useState(start);
  const [problem, setProblem] = useState<Refused | 'failed'>();
  const [busy, setBusy] = useState(false);
  /** A new one each time, also for the same place. */
  const [focus, setFocus] = useState<Focus>();
  const closed = useRef<AbortController>(undefined);

  const ask = useCallback(
    async (closing: AbortSignal, before?: Part<Row, Next>, isPressed = false) => {
      const signal = AbortSignal.any([closing, AbortSignal.timeout(20_000)]);
      const answer = await load(before?.next, signal).catch(() => 'failed' as const);
      if (closing.aborted) {
        return;
      }
      setBusy(false);
      if (typeof answer === 'string') {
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
        const rows = together(before.rows, answer.rows);
        setPart({ rows, next: answer.next });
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
    [load, onSessionChanged],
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
    const heading = document.querySelector<HTMLElement>('h1');
    const row = focus.id === undefined ? null : document.getElementById(focus.id);
    const now = document.activeElement;
    if (!focus.isPolite) {
      (row ?? heading)?.focus();
    } else if (now === heading || now === document.body) {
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
  return { rows: part?.rows, hasMore: Boolean(part?.next), problem, busy, more };
}
