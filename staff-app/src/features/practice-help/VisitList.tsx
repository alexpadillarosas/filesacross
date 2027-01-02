import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findVisits, type PracticeVisit } from '../../api/practiceHelp';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { useMomentText } from '../../shared/useMomentText';

/** When the Super Admin acted in which practice, and what was looked at. Only for the Super Admin. */
export function VisitList({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [found, setFound] = useState<{ visits: PracticeVisit[]; more: boolean }>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findVisits(signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === undefined) {
        setFailed(true);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [tries, onSessionChanged]);

  if (!found) {
    return (
      <>
        <p aria-live="polite">{!failed && t('help.loading')}</p>
        <Problem text={failed ? t('help.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('help.again')}
            onClick={() => {
              setFailed(false);
              setTries(tries + 1);
            }}
          />
        )}
      </>
    );
  }
  return (
    <>
      <p>{t('help.logHelp')}</p>
      {found.visits.length === 0 ? (
        <p>{t('help.none')}</p>
      ) : (
        <ul className="grid gap-3">
          {found.visits.map(({ id, kind, at, practiceName, page }) => (
            <li key={id} className="grid gap-1 border-t border-line pt-2 wrap-anywhere">
              <p className="text-sm text-soft">{momentText(at)}</p>
              <p className="font-semibold">{practiceName}</p>
              <p>
                {kind === 'PRACTICE_PAGE_SEEN'
                  ? t(`help.visit.${kind}`, { page: page && t(`help.page.${page}`) })
                  : t(`help.visit.${kind}`)}
              </p>
            </li>
          ))}
        </ul>
      )}
      {found.more && <p className="text-sm text-soft">{t('help.more')}</p>}
    </>
  );
}
