import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { listPractices, type Practice } from '../../api/practices';
import { groupAbn } from '../../shared/abn';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

interface PracticeListProps {
  onAdd: () => void;
  onSessionChanged: () => void;
}

/** Every practice, for the Super Admin. */
export function PracticeList({ onAdd, onSessionChanged }: PracticeListProps) {
  const { t } = useTranslation();
  const [practices, setPractices] = useState<Practice[]>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await listPractices(signal).catch(() => 'problem' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'problem') {
        setFailed(true);
      } else {
        setPractices(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [tries, onSessionChanged]);

  if (!practices) {
    return (
      <>
        <p aria-live="polite">{!failed && t('practices.loading')}</p>
        <Problem text={failed ? t('practices.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('practices.again')}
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
      {practices.length === 0 ? (
        <p>{t('practices.empty')}</p>
      ) : (
        <ul className="grid gap-3">
          {practices.map(({ id, name, abn, check, switchedOn }) => (
            <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
              <h2 className="font-bold wrap-anywhere">{name}</h2>
              <p className="text-sm text-soft">{t('practices.abn', { abn: groupAbn(abn) })}</p>
              <p className="justify-self-start rounded-lg bg-needbg px-2 py-1 text-sm font-semibold text-need">
                {t(`practices.check.${check}`)}
              </p>
              <p className="text-sm">
                {t(
                  switchedOn.includes('TRANSFERS')
                    ? 'practices.transfersOn'
                    : 'practices.transfersOff',
                )}
              </p>
              <Link
                to={`/people/${id}`}
                className="justify-self-start rounded py-1 text-act underline"
              >
                {t('practices.people', { name })}
              </Link>
            </li>
          ))}
        </ul>
      )}
      <MainButton label={t('practices.add')} onClick={onAdd} />
    </>
  );
}
