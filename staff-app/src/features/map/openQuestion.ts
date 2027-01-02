import { useCallback, useRef } from 'react';
import {
  findOpenMark,
  findOpenRequests,
  type OpenMark,
  type OpenRequests,
} from '../../api/openRequests';

export type OpenAnswer = OpenRequests | OpenMark | 'practice-suspended' | 'session-changed';

/**
 * Asks for the open Requests of the practice: first only whether anything changed, once their mark is
 * known.
 */
export function useOpenQuestion(practice: string, email: string) {
  const known = useRef<OpenMark>(undefined);
  const ask = useCallback(
    async (signal: AbortSignal): Promise<OpenAnswer> => {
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
    [practice, email],
  );
  /** The mark of the answer that counts now, or nothing after a refusal. */
  const keep = useCallback((mark: OpenMark | undefined) => {
    known.current = mark;
  }, []);
  return { ask, keep };
}
