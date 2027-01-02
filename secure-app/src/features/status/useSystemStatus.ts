import { useEffect, useState } from 'react';
import { isSystemRunning } from '../../api/status';

export type SystemStatus = 'checking' | 'running' | 'problem';

const LONGEST_WAIT = 4000;
const PAUSE = 3000;

/** Asks again and again, so the page notices a problem, and its end, within 10 seconds. */
export function useSystemStatus(): SystemStatus {
  const [status, setStatus] = useState<SystemStatus>('checking');

  useEffect(() => {
    const closed = new AbortController();
    let next: ReturnType<typeof setTimeout> | undefined;

    async function ask() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(LONGEST_WAIT)]);
      const running = await isSystemRunning(signal).catch(() => false);
      if (!closed.signal.aborted) {
        setStatus(running ? 'running' : 'problem');
        next = setTimeout(() => void ask(), PAUSE);
      }
    }

    void ask();
    return () => {
      closed.abort();
      clearTimeout(next);
    };
  }, []);

  return status;
}
