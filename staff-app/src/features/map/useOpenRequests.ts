import { useCallback, useState, type RefObject } from 'react';
import type { OpenRequest } from '../../api/openRequests';
import { useRepeatedly } from '../../shared/useRepeatedly';
import { oldPracticesOf, placeIslands, type Slots } from './layout';
import { lookAtMap, type Look } from './look';
import { useOpenQuestion, type OpenAnswer } from './openQuestion';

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
  const { ask: question, keep } = useOpenQuestion(practice, email);

  const ask = useCallback(
    (signal: AbortSignal) => {
      onAsk();
      return question(signal);
    },
    [question, onAsk],
  );
  const onAnswer = useCallback(
    (answer: OpenAnswer) => {
      if (typeof answer === 'string') {
        // Nothing of the practice stays on the screen, and the session says what comes next.
        keep(undefined);
        setShown(undefined);
        onSessionChanged();
        return 15;
      }
      if (!('requests' in answer)) {
        return answer.askAgainSeconds;
      }
      const { requests, now } = answer;
      keep(now);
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
    [slotsRef, keep, onSessionChanged],
  );
  return { shown, ...useRepeatedly({ ask, onAnswer, startAfter: 0 }) };
}
