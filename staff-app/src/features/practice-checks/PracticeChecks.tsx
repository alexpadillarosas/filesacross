import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findChecks, type PracticeChecks as Found } from '../../api/practiceChecks';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { CheckParts } from './CheckParts';

interface PracticeChecksProps {
  practice: string;
  onSessionChanged: () => void;
}

/** Whether one practice is genuine, for the Super Admin. */
export function PracticeChecks({ practice, onSessionChanged }: PracticeChecksProps) {
  const { t } = useTranslation();
  const [found, setFound] = useState<Found>();
  const [problem, setProblem] = useState<'not-found' | 'load-failed'>();
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findChecks(practice, signal).catch(() => 'load-failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'not-found' || answer === 'load-failed') {
        setProblem(answer);
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (found) {
    return (
      <CheckParts
        practice={practice}
        now={found}
        onChanged={setFound}
        onSessionChanged={onSessionChanged}
      />
    );
  }
  const texts = { 'not-found': t('people.notFound'), 'load-failed': t('checks.loadFailed') };
  return (
    <>
      <p aria-live="polite">{!problem && t('checks.loading')}</p>
      <Problem text={problem && texts[problem]} />
      {problem === 'load-failed' && (
        <MainButton
          label={t('checks.again')}
          onClick={() => {
            setProblem(undefined);
            setTries(tries + 1);
          }}
        />
      )}
    </>
  );
}
