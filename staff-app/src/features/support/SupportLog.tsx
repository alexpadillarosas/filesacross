import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findSupportOpenings } from '../../api/support';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { Loading } from './Loading';
import { TimesNote } from './TimesNote';
import { useFound } from './useFound';

/** Who opened which Request in the support view, and when. It names no Patient. */
export function SupportLog({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const newest = useCallback((signal: AbortSignal) => findSupportOpenings(undefined, signal), []);
  const { found, setFound, hasFailed, again } = useFound(newest, onSessionChanged);
  const [busy, setBusy] = useState(false);
  const leaving = useRef<AbortController>(undefined);
  useEffect(
    () => () => {
      leaving.current?.abort();
    },
    [],
  );
  const [hasOlderFailed, setOlderFailed] = useState(false);
  /** The first of those that were loaded last. */
  const [firstNew, setFirstNew] = useState<string>();
  useEffect(() => {
    if (firstNew) {
      document.getElementById(firstNew)?.focus();
    }
  }, [firstNew]);
  if (!found) {
    return <Loading hasFailed={hasFailed} onAgain={again} />;
  }
  const { openings, more } = found;

  async function loadOlder() {
    setBusy(true);
    setOlderFailed(false);
    const before = openings.at(-1)?.id;
    const closed = new AbortController();
    leaving.current = closed;
    const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
    const answer = await findSupportOpenings(before, signal).catch(() => 'problem' as const);
    if (closed.signal.aborted) {
      return;
    }
    setBusy(false);
    if (typeof answer === 'object') {
      setFound({ openings: [...openings, ...answer.openings], more: answer.more });
      setFirstNew(answer.openings[0]?.id);
      return;
    }
    setOlderFailed(true);
    if (answer === 'session-changed') {
      onSessionChanged();
    }
  }

  return (
    <>
      <p>{t('support.logLead')}</p>
      <TimesNote />
      {openings.length === 0 ? (
        <p>{t('support.emptyLog')}</p>
      ) : (
        <ul className="grid gap-3">
          {openings.map(({ id, at, by, byRemoved, practice, reference }) => (
            <li
              key={id}
              id={id}
              tabIndex={-1}
              className="grid gap-1 border-t border-line pt-2 wrap-anywhere"
            >
              <p className="text-sm text-soft">{momentText(at)}</p>
              <p className="font-semibold">{reference ?? t('support.deleted')}</p>
              {practice && <p>{practice}</p>}
              <p className="text-sm">
                {t('support.openedBy', {
                  name: by ?? t(byRemoved ? 'support.somebodyRemoved' : 'support.somebody'),
                })}
              </p>
            </li>
          ))}
        </ul>
      )}
      <Problem text={hasOlderFailed ? t('support.failed') : undefined} />
      {more && (
        <TextButton
          label={t(busy ? 'support.finding' : 'support.older')}
          busy={busy}
          onClick={() => void loadOlder()}
        />
      )}
    </>
  );
}
