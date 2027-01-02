import { useContext, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { startHelping, stopHelping } from '../../api/practiceHelp';
import { listPractices, type Practice } from '../../api/practices';
import { groupAbn } from '../../shared/abn';
import { isProblem } from '../../shared/emailStates';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { dateOf, timeOf, TimeZone } from '../../shared/times';
import { useMomentText } from '../../shared/useMomentText';

const LOOKS = {
  NOT_CHECKED: 'bg-needbg text-need',
  READY: 'bg-needbg text-need',
  CHECKED: 'bg-okbg text-ok',
};
const ALL_CHECKS = 3;

interface PracticeListProps {
  onAdd: () => void;
  /** With the ID of the entry, which this tab names from now on. */
  onHelp: (entry: string, name: string) => void;
  onSessionChanged: () => void;
}

/** Every practice, for the Super Admin. */
export function PracticeList({ onAdd, onHelp, onSessionChanged }: PracticeListProps) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const momentText = useMomentText();
  const [practices, setPractices] = useState<Practice[]>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  /** The ID of the practice whose button was pressed. */
  const [starting, setStarting] = useState<string>();
  const [notStarted, setNotStarted] = useState<{ id: string; text: string }>();

  /** Somebody went on to another page, so nothing may happen here any more. */
  const hasLeft = useRef(false);
  useEffect(() => {
    hasLeft.current = false;
    return () => {
      hasLeft.current = true;
    };
  }, []);

  async function help({ id, name }: Practice) {
    setStarting(id);
    setNotStarted(undefined);
    const answer = await startHelping(id).catch(() => 'problem' as const);
    if (hasLeft.current) {
      if (typeof answer === 'object') {
        // When this fails, it ends by itself after some time.
        await stopHelping(answer.entry).catch(() => undefined);
      }
      return;
    }
    if (typeof answer === 'object') {
      onHelp(answer.entry, name);
    } else if (answer === 'session-changed') {
      onSessionChanged();
    } else {
      setStarting(undefined);
      setNotStarted({
        id,
        text: t(answer === 'not-found' ? 'people.notFound' : 'help.startFailed'),
      });
    }
  }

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
          {practices.map((practice) => {
            const { id, name, abn, check, checks } = practice;
            const { changedSinceCheck, emailState, switchedOn } = practice;
            const { suspendedSince, newRequestsStoppedSince } = practice;
            return (
              <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
                <h2 className="font-bold wrap-anywhere">{name}</h2>
                <p className="text-sm text-soft">{t('practices.abn', { abn: groupAbn(abn) })}</p>
                <p
                  className={`justify-self-start rounded-lg px-2 py-1 text-sm font-semibold ${LOOKS[check]}`}
                >
                  {t(`practices.check.${check}`)}
                </p>
                {suspendedSince && (
                  <p className="text-sm font-semibold text-need">
                    {t('practices.suspendedSince', { moment: momentText(suspendedSince) })}
                  </p>
                )}
                {newRequestsStoppedSince && (
                  <p className="text-sm font-semibold text-need">
                    {t('practices.stoppedSince', { moment: momentText(newRequestsStoppedSince) })}
                  </p>
                )}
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
                <Link
                  to={`/stops/${id}`}
                  className="justify-self-start rounded py-1 text-act underline"
                >
                  {t('practices.stops', { name })}
                </Link>
                <Link
                  to={`/public-pages/${id}`}
                  className="justify-self-start rounded py-1 text-act underline"
                >
                  {t('practices.publicPage', { name })}
                </Link>
                <TextButton
                  label={t('help.start', { name })}
                  busy={starting !== undefined}
                  onClick={() => void help(practice)}
                />
                {notStarted?.id === id && <Problem takesFocus text={notStarted.text} />}
              </li>
            );
          })}
        </ul>
      )}
      <MainButton label={t('practices.add')} onClick={onAdd} />
    </>
  );
}
