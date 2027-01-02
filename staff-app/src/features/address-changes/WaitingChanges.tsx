import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findWaitingChanges, type AddressChange } from '../../api/addressChanges';
import type { OldPractice } from '../../api/directory';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

interface WaitingChangesProps {
  practice: string;
  onChoose: (entry: OldPractice) => void;
  onSessionChanged: () => void;
}

/** New addresses that nobody has decided about. Nothing is there when nothing waits. */
export function WaitingChanges({ practice, onChoose, onSessionChanged }: WaitingChangesProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [found, setFound] = useState<AddressChange[]>([]);
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findWaitingChanges(practice, signal).catch(() => 'failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'failed') {
        setFailed(true);
      } else if (typeof answer === 'object') {
        setFound(answer);
      }
      // Otherwise the practice can't use the list at all, and the search says so.
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (failed) {
    return (
      <>
        <Problem text={t('change.waitingFailed')} />
        <TextButton
          label={t('change.again')}
          onClick={() => {
            setFailed(false);
            setTries(tries + 1);
          }}
        />
      </>
    );
  }
  if (found.length === 0) {
    return null;
  }
  return (
    <section className="grid gap-3">
      <h2 className="font-bold">{t('change.waiting')}</h2>
      <p>{t('change.waitingHelp')}</p>
      <ul className="grid gap-3">
        {found.map(({ id, oldPractice, proposedBy, proposedAt, own, state }) => (
          <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere">
            <TextButton
              label={t('directory.place', {
                name: oldPractice.name,
                suburb: oldPractice.suburb,
                state: oldPractice.state,
              })}
              onClick={() => {
                onChoose(oldPractice);
              }}
            />
            <p className="text-sm text-soft">
              {t('change.proposedAt', {
                by: own ? t('call.you') : (proposedBy ?? t('call.somebody')),
                moment: momentText(proposedAt),
              })}
            </p>
            <p className="text-sm text-soft">{t(`change.state.${state}`)}</p>
          </li>
        ))}
      </ul>
    </section>
  );
}
