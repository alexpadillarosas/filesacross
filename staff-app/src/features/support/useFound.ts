import { useEffect, useState } from 'react';

/**
 * What a page of the support view shows once the server has answered.
 *
 * @param load the same function as long as it asks for the same
 */
export function useFound<T extends object>(
  load: (signal: AbortSignal) => Promise<T | 'session-changed'>,
  onSessionChanged: () => void,
) {
  const [found, setFound] = useState<T>();
  const [hasFailed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function ask() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await load(signal).catch(() => 'problem' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setFound(answer);
        return;
      }
      setFailed(true);
      if (answer === 'session-changed') {
        onSessionChanged();
      }
    }
    void ask();
    return () => {
      closed.abort();
    };
  }, [load, tries, onSessionChanged]);

  return {
    found,
    setFound,
    hasFailed,
    again: () => {
      setFailed(false);
      setTries(tries + 1);
    },
  };
}
