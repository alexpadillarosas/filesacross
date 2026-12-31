import { useCallback, useContext, useEffect, useRef, useState } from 'react';
import { Updates } from './updates';

const LONGEST_WAIT = 15_000;
/** In seconds, whatever the server says. */
const SHORTEST_PAUSE = 5;
const LONGEST_PAUSE = 60;

/** Seconds until the next try, after so many without an answer. */
export const pauseAfter = (failures: number, pause: number) =>
  Math.max(pause, Math.min(LONGEST_PAUSE, pause * 2 ** failures) * (0.8 + 0.2 * Math.random()));

interface Repeated<Answer> {
  /** Always the same function for the same question. Rejects when there was no answer. */
  ask: (signal: AbortSignal) => Promise<Answer>;
  /** Only for the newest question. Gives the seconds until the next one. */
  onAnswer: (answer: Answer) => number;
  /** What an answer waits for before it counts, so many milliseconds at most. */
  rest?: (signal: AbortSignal, longest: number) => Promise<void>;
  /** In milliseconds, when a question may take longer than usual. */
  longestWait?: number;
  /** Seconds before the first question. Without it, only a press asks. */
  startAfter: number | undefined;
}

/**
 * Asks the server again and again, but not in a tab that nobody sees, and not while it is stopped.
 * When the tab is seen again, it asks at once. Only one question is open at a time: another one ends
 * the one before, whose answer then never counts, however late it comes. No question makes a session
 * longer. Without answers the pauses get longer, and not the same for everybody, so that a server that
 * comes back isn't asked by all of them at once.
 */
export function useRepeatedly<Answer>(repeated: Repeated<Answer>) {
  const { ask, onAnswer, rest, startAfter, longestWait = LONGEST_WAIT } = repeated;
  const { isPaused, checks, onChecked, changes } = useContext(Updates);
  /** Whether the last question had no answer. */
  const [hasFailed, setFailed] = useState(false);
  const now = useRef<(isCheck?: boolean) => void>(undefined);
  const hasAnswer = useRef(false);
  const wasPaused = useRef(false);
  const start = useRef(startAfter);
  useEffect(() => {
    start.current = startAfter;
  }, [startAfter]);
  const isOn = startAfter !== undefined;

  useEffect(() => {
    const closed = new AbortController();
    let open: AbortController | undefined;
    let next: ReturnType<typeof setTimeout> | undefined;
    let pause = 15;
    let failures = 0;
    const isRepeated = isOn && !isPaused;

    async function go(isCheck = false) {
      clearTimeout(next);
      open?.abort();
      const own = new AbortController();
      open = own;
      const ends = AbortSignal.any([closed.signal, own.signal]);
      const signal = AbortSignal.any([ends, AbortSignal.timeout(longestWait)]);
      const answer = await ask(signal).then(
        (value) => ({ value }),
        () => undefined,
      );
      if (answer && !ends.aborted) {
        await rest?.(ends, pause * 1000);
      }
      if (ends.aborted) {
        return;
      }
      setFailed(answer === undefined);
      if (answer) {
        hasAnswer.current = true;
        failures = 0;
        pause = Math.max(SHORTEST_PAUSE, onAnswer(answer.value));
        if (isCheck) {
          onChecked();
        }
        later(pause);
      } else {
        failures++;
        later(pauseAfter(failures, pause));
      }
    }
    const later = (seconds: number) => {
      clearTimeout(next);
      if (isRepeated) {
        next = setTimeout(goWhenSeen, seconds * 1000);
      }
    };
    const goWhenSeen = () => {
      // What was never there is loaded, also while it is stopped.
      const isFirst = isOn && start.current === 0 && !hasAnswer.current;
      if ((isRepeated || isFirst) && document.visibilityState === 'visible') {
        void go();
      }
    };
    if (start.current && !hasAnswer.current && !wasPaused.current) {
      later(start.current);
    } else {
      goWhenSeen();
    }
    wasPaused.current ||= isPaused;
    now.current = (isCheck) => void go(isCheck);
    document.addEventListener('visibilitychange', goWhenSeen);
    return () => {
      closed.abort();
      clearTimeout(next);
      document.removeEventListener('visibilitychange', goWhenSeen);
    };
  }, [ask, onAnswer, rest, isOn, isPaused, onChecked, longestWait]);

  const seen = useRef(checks);
  useEffect(() => {
    if (seen.current !== checks) {
      seen.current = checks;
      now.current?.(true);
    }
  }, [checks]);
  const known = useRef(changes);
  useEffect(() => {
    if (known.current !== changes) {
      known.current = changes;
      now.current?.();
    }
  }, [changes]);

  const askNow = useCallback(() => {
    now.current?.();
  }, []);
  return { hasFailed, askNow };
}
