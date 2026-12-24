import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findOwnPractice } from '../../api/practices';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

interface OwnPracticeProps {
  practice: string;
  onSessionChanged: () => void;
}

/** The name of the practice that a person belongs to. There is nothing else to see yet. */
export function OwnPractice({ practice, onSessionChanged }: OwnPracticeProps) {
  const { t } = useTranslation();
  const [name, setName] = useState<string>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findOwnPractice(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === undefined) {
        setFailed(true);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setName(answer.name);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (name !== undefined) {
    return (
      <>
        <h2 className="text-lg font-bold wrap-anywhere">{name}</h2>
        <p>{t('home.empty')}</p>
      </>
    );
  }
  return (
    <>
      <p aria-live="polite">{!failed && t('home.loading')}</p>
      <Problem text={failed ? t('home.loadFailed') : undefined} />
      {failed && (
        <MainButton
          label={t('home.again')}
          onClick={() => {
            setFailed(false);
            setTries(tries + 1);
          }}
        />
      )}
    </>
  );
}
