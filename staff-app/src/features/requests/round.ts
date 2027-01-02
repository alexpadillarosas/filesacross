import { useState } from 'react';
import type { OpenedRequest } from '../../api/requests';

/**
 * Changes each time that a closed Request is opened again. As a key, it makes a part of the page new,
 * because what was said or chosen there was about the time before.
 */
export const roundOf = ({ history }: OpenedRequest): string =>
  history.find(({ from }) => from === 'CLOSED')?.id ?? '';

/** What a part of the page says about the time before the Request closed. */
export function useWhenItCloses({ status }: OpenedRequest, drop: () => void): void {
  const isClosed = status === 'CLOSED';
  const [wasClosed, setWasClosed] = useState(isClosed);
  if (isClosed !== wasClosed) {
    setWasClosed(isClosed);
    if (isClosed) {
      drop();
    }
  }
}

/** That a press came too late is still so once it is closed. Nothing else is. */
export const ifTooLate = <T>(refusal: T | undefined): T | undefined =>
  (typeof refusal === 'object' && refusal !== null && 'result' in refusal
    ? refusal.result
    : refusal) === 'request-ended'
    ? refusal
    : undefined;
