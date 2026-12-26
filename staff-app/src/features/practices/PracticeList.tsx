import { useContext, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { listPractices, type Practice } from '../../api/practices';
import { groupAbn } from '../../shared/abn';
import { isProblem } from '../../shared/emailStates';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { dateOf, timeOf, TimeZone } from '../../shared/times';

const LOOKS = {
  NOT_CHECKED: 'bg-needbg text-need',
  READY: 'bg-needbg text-need',
  CHECKED: 'bg-okbg text-ok',
};
const ALL_CHECKS = 3;

interface PracticeListProps {
  onAdd: () => void;
  onSessionChanged: () => void;
}

/** Every practice, for the Super Admin. */
export function PracticeList({ onAdd, onSessionChanged }: PracticeListProps) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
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
          {practices.map(
            ({ id, name, abn, check, checks, changedSinceCheck, emailState, switchedOn }) => (
              <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
                <h2 className="font-bold wrap-anywhere">{name}</h2>
                <p className="text-sm text-soft">{t('practices.abn', { abn: groupAbn(abn) })}</p>
                <p
                  className={`justify-self-start rounded-lg px-2 py-1 text-sm font-semibold ${LOOKS[check]}`}
                >
                  {t(`practices.check.${check}`)}
                </p>
                {changedSinceCheck && (
                  <p className="text-sm font-semibold text-need">
                    {t('practices.changedSinceCheck')}
                  </p>
                )}
                {emailState && isProblem(emailState) && (
                  <p className="text-sm font-semibold text-need">
                    {t('checks.emailProblem', { state: t(`people.emailState.${emailState}`) })}
                  </p>
                )}
                {checks.length > 0 && (
                  <div className="grid gap-1 text-sm">
                    {checks.length < ALL_CHECKS && (
                      <p>{t('practices.checksSoFar', { count: checks.length, all: ALL_CHECKS })}</p>
                    )}
                    {checks.map(({ kind, by, at }) => (
                      <p key={kind} className="text-soft wrap-anywhere">
                        {t('practices.checkedBy', {
                          kind: t(`practices.kind.${kind}`),
                          by,
                          date: dateOf(at, i18n.language, timeZone),
                          time: timeOf(at, i18n.language, timeZone),
                        })}
                      </p>
                    ))}
                  </div>
                )}
                <p className="text-sm">
                  {t(
                    switchedOn.includes('TRANSFERS')
                      ? 'practices.transfersOn'
                      : 'practices.transfersOff',
                  )}
                </p>
                <Link
                  to={`/checks/${id}`}
                  className="justify-self-start rounded py-1 text-act underline"
                >
                  {t('practices.checksOf', { name })}
                </Link>
                <Link
                  to={`/people/${id}`}
                  className="justify-self-start rounded py-1 text-act underline"
                >
                  {t('practices.people', { name })}
                </Link>
              </li>
            ),
          )}
        </ul>
      )}
      <MainButton label={t('practices.add')} onClick={onAdd} />
    </>
  );
}
