import { useCallback, useRef, useState, type RefObject } from 'react';
import {
  findOpenMark,
  findOpenRequests,
  type OpenMark,
  type OpenRequest,
  type OpenRequests,
} from '../../api/openRequests';
import { useRepeatedly } from '../../shared/useRepeatedly';
import { oldPracticesOf, placeIslands, type Slots } from './layout';
import { lookAtMap, type Look } from './look';

interface Shown {
  /** Another one for each answer. */
  number: number;
  requests: OpenRequest[];
  /** What was there before, once something changed. */
  before?: OpenRequest[] | undefined;
  slots: Slots;
  look: Look;
  /** So the server sent none of them. */
  isTooMany: boolean;
}

type Answer = OpenRequests | OpenMark | 'practice-suspended' | 'session-changed';

interface OpenRequestsProps {
  practice: string;
  email: string;
  /** Where each island stands. It is kept for as long as the page is open. */
  slotsRef: RefObject<Slots>;
  /** With each question to the server. */
  onAsk: () => void;
  onSessionChanged: () => void;
}

/** The open Requests of the practice, as they are now. */
export function useOpenRequests(props: OpenRequestsProps) {
  const { practice, email, slotsRef, onAsk, onSessionChanged } = props;
  const [shown, setShown] = useState<Shown>();
  const known = useRef<OpenMark>(undefined);

  const ask = useCallback(
    async (signal: AbortSignal): Promise<Answer> => {
      onAsk();
      if (known.current) {
        const now = await findOpenMark(practice, email, signal);
        // Another question took its place.
        signal.throwIfAborted();
        if (typeof now === 'string' || now.mark === known.current.mark) {
          return now;
        }
      }
      return findOpenRequests(practice, email, signal);
    },
    [practice, email, onAsk],
  );
  const onAnswer = useCallback(
    (answer: Answer) => {
      if (typeof answer === 'string') {
        // Nothing of the practice stays on the screen, and the session says what comes next.
        known.current = undefined;
        setShown(undefined);
        onSessionChanged();
        return 15;
      }
      if (!('requests' in answer)) {
        return answer.askAgainSeconds;
      }
      const { requests, now } = answer;
      known.current = now;
      const look = lookAtMap();
      const isTooMany = !now.mark;
      if (!isTooMany) {
        slotsRef.current = placeIslands(
          slotsRef.current,
          oldPracticesOf(requests).map(({ id }) => id),
        );
      }
      const places = slotsRef.current;
      setShown((before) => ({
        number: (before?.number ?? 0) + 1,
        requests,
        before: before?.isTooMany || isTooMany ? undefined : before?.requests,
        ...{ slots: places, look, isTooMany },
      }));
      return now.askAgainSeconds;
    },
    [slotsRef, onSessionChanged],
  );
  return { shown, ...useRepeatedly({ ask, onAnswer, startAfter: 0 }) };
}
