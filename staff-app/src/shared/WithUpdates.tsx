import { useCallback, useMemo, useState, type ReactNode } from 'react';
import { Updates } from './updates';

/** Around a page that keeps itself up to date. What was chosen ends with the page. */
export function WithUpdates({ children }: { children: ReactNode }) {
  const [isPaused, pause] = useState(false);
  const [checks, setChecks] = useState(0);
  const [answers, setAnswers] = useState(0);
  const check = useCallback(() => {
    setChecks((before) => before + 1);
  }, []);
  const onChecked = useCallback(() => {
    setAnswers((before) => before + 1);
  }, []);
  const [changes, setChanges] = useState(0);
  const tellChanged = useCallback(() => {
    setChanges((before) => before + 1);
  }, []);
  const updates = useMemo(
    () => ({ isPaused, pause, checks, check, answers, onChecked, changes, tellChanged }),
    [isPaused, checks, check, answers, onChecked, changes, tellChanged],
  );
  return <Updates value={updates}>{children}</Updates>;
}
