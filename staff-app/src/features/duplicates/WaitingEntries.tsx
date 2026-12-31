import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findWaitingEntries, type WaitingEntries as Found } from '../../api/waitingEntries';
import { Detail } from '../../shared/Detail';
import { LINK } from '../../shared/link';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

/** The oldest first. Part by part, because one practice can add many. */
export function WaitingEntries({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [found, setFound] = useState<Found>();
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState(true);
  /** The part to load: after which entry, and a new object for each try. */
  const [part, setPart] = useState<{ after?: string | undefined }>({});

  useEffect(() => {
    const closing = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closing.signal, AbortSignal.timeout(20_000)]);
      const answer = await findWaitingEntries(part.after, signal).catch(() => 'failed' as const);
      if (closing.signal.aborted) {
        return;
      }
      setBusy(false);
      if (typeof answer === 'object') {
        const ids = answer.entries.map((entry) => entry.oldPractice.id);
        setFound((before) => ({
          entries: [
            ...(before?.entries ?? []).filter((entry) => !ids.includes(entry.oldPractice.id)),
            ...answer.entries,
          ],
          more: answer.more,
        }));
        return;
      }
      setFailed(true);
      if (answer === 'session-changed') {
        onSessionChanged();
      }
    }
    void load();
    return () => {
      closing.abort();
    };
  }, [part, onSessionChanged]);

  const goOn = () => {
    setBusy(true);
    setFailed(false);
    setPart({ after: found?.entries.at(-1)?.oldPractice.id });
  };
  return (
    <>
      <p>{t('duplicates.help')}</p>
      <p aria-live="polite" className={busy ? undefined : 'sr-only'}>
        {busy && t('duplicates.loading')}
      </p>
      {found?.entries.length === 0 && <p>{t('duplicates.none')}</p>}
      <ul className="grid gap-3">
        {found?.entries.map(({ oldPractice, practiceName, addedAt }) => {
          const { id, name, suburb, state } = oldPractice;
          return (
            <li key={id} className="grid gap-2 rounded-xl border border-line px-4 py-3">
              <Link to={`/duplicates/${id}`} className={LINK}>
                {t('directory.place', { name, suburb, state })}
              </Link>
              <dl className="grid gap-2">
                <Detail label={t('duplicates.practice')}>{practiceName}</Detail>
                <Detail label={t('duplicates.addedAt')}>{momentText(addedAt)}</Detail>
              </dl>
            </li>
          );
        })}
      </ul>
      <Problem text={failed ? t('duplicates.loadFailed') : undefined} />
      {(failed || found?.more) && (
        <TextButton
          label={t(failed ? 'directory.again' : 'duplicates.more')}
          busy={busy}
          onClick={goOn}
        />
      )}
    </>
  );
}
