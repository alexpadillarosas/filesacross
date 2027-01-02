import { useCallback, useRef, useState } from 'react';
import { findNeedsYou, findNeedsYouMark, type NeedsYou } from '../../api/needsYou';
import type { OpenMark } from '../../api/openRequests';
import { usePointerRest } from '../../shared/usePointerRest';
import { useRepeatedly } from '../../shared/useRepeatedly';

type Answer = NeedsYou | OpenMark | 'practice-suspended' | 'session-changed';

interface NeedsYouProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** The ID of the list. While a pointer is over it, no row moves away. */
  list: string;
  /** Just before other rows are shown. */
  onChange: () => void;
  onSessionChanged: () => void;
}

/** What waits for this person, as it is now: first only whether anything changed, then the rows. */
export function useNeedsYou(props: NeedsYouProps) {
  const { practice, email, list, onChange, onSessionChanged } = props;
  const [shown, setShown] = useState<NeedsYou>();
  const known = useRef<string>(undefined);
  const ask = useCallback(
    async (signal: AbortSignal): Promise<Answer> => {
      if (known.current !== undefined) {
        const now = await findNeedsYouMark(practice, email, signal);
        // Another question took its place.
        signal.throwIfAborted();
        if (typeof now === 'string' || now.mark === known.current) {
          return now;
        }
      }
      return findNeedsYou(practice, email, signal);
    },
    [practice, email],
  );
  const onAnswer = useCallback(
    (answer: Answer) => {
      if (typeof answer === 'string') {
        // Nothing of the practice stays on the screen, and the session says what comes next.
        known.current = undefined;
        onChange();
        setShown(undefined);
        onSessionChanged();
        return 15;
      }
      if (!('tasks' in answer)) {
        return answer.askAgainSeconds;
      }
      known.current = answer.now.mark ?? undefined;
      onChange();
      setShown(answer);
      return answer.now.askAgainSeconds;
    },
    [onChange, onSessionChanged],
  );
  const rest = usePointerRest(list);
  return { shown, ...useRepeatedly({ ask, onAnswer, rest, startAfter: 0 }) };
}
