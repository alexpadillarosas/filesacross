import { useContext, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { isReset, type Person } from '../../api/people';
import { findReset, recordResetCall, type ResetOverview, type WrongCall } from '../../api/resets';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { isHopeless } from '../../shared/emailStates';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { timeOf, TimeZone } from '../../shared/times';
import { ResetForm, ResetState } from './ResetForm';

interface PracticeAdminResetProps {
  practice: string;
  person: string;
  /** While acting in the practice, its checks can't be recorded. */
  isHelping: boolean;
  onDone: (person: Person) => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** For the Super Admin: first the call to the checked number, then the reset. */
export function PracticeAdminReset(props: PracticeAdminResetProps) {
  const { practice, person, isHelping, onDone, onSessionChanged, onBack } = props;
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const [now, setNow] = useState<ResetOverview>();
  const [problem, setProblem] = useState<
    'not-found' | 'not-allowed' | 'call-needed' | 'number-not-checked'
  >();
  /** Apart from the other problems, because it can come on top of them. */
  const [loadFailed, setLoadFailed] = useState(false);
  const [recorded, setRecorded] = useState(false);
  const [tries, setTries] = useState(0);
  const top = useRef<HTMLParagraphElement>(null);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findReset(practice, person, signal).catch(() => 'load-failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      setLoadFailed(answer === 'load-failed');
      if (typeof answer === 'object') {
        setNow(answer);
        if (answer.checkedPhone) {
          setProblem((before) => (before === 'number-not-checked' ? undefined : before));
        }
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer !== 'load-failed') {
        setProblem(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, person, tries, onSessionChanged]);

  const back = <TextButton label={t('invite.toList')} onClick={onBack} />;
  const loadAgain = (
    <MainButton
      label={t('people.again')}
      onClick={() => {
        // The button goes away, and something must keep the focus.
        top.current?.focus();
        setLoadFailed(false);
        setTries(tries + 1);
      }}
    />
  );
  if (problem === 'not-found' || problem === 'not-allowed') {
    return (
      <>
        <Problem
          takesFocus
          text={t(problem === 'not-found' ? 'reset.not-found' : 'reset.not-allowedCall')}
        />
        {back}
      </>
    );
  }
  if (!now) {
    return (
      <>
        <p aria-live="polite">{!loadFailed && t('reset.loading')}</p>
        <Problem text={loadFailed ? t('reset.load-failed') : undefined} />
        {loadFailed && loadAgain}
        {back}
      </>
    );
  }
  const { checkedPhone, callCountsUntil } = now;
  const about = (
    <>
      <p ref={top} tabIndex={-1} className="font-semibold wrap-anywhere">
        {now.practiceName}
      </p>
      <Problem takesFocus text={problem && t(`reset.${problem}`)} />
      <Problem text={loadFailed ? t('reset.old') : undefined} />
      {loadFailed && loadAgain}
    </>
  );
  // No call can help then.
  if (isReset(now.person) && isHopeless(now.person.emailState)) {
    return (
      <>
        {about}
        <p className="wrap-anywhere">
          {t('reset.callFor', {
            name: now.person.name ?? now.person.email,
            email: now.person.email,
          })}
        </p>
        <ResetState person={now.person} own={false} />
        {back}
      </>
    );
  }
  if (!checkedPhone) {
    return (
      <>
        {about}
        {!problem && <p>{t('reset.number-not-checked')}</p>}
        {isHelping ? (
          <p>{t('help.checksAfterLeaving')}</p>
        ) : (
          <Link
            to={`/checks/${practice}`}
            className="justify-self-start rounded py-1 text-act underline"
          >
            {t('reset.toChecks')}
          </Link>
        )}
        {back}
      </>
    );
  }
  const phoneWarning = now.phoneChanged && (
    <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('reset.phoneChanged')}</p>
  );
  if (!callCountsUntil) {
    return (
      <>
        {about}
        {phoneWarning}
        <p className="wrap-anywhere">
          {t('reset.callFor', {
            name: now.person.name ?? now.person.email,
            email: now.person.email,
          })}
        </p>
        <CallBefore
          practice={practice}
          person={person}
          phone={checkedPhone}
          onRecorded={(overview) => {
            setProblem(undefined);
            setRecorded(true);
            setNow(overview);
          }}
          onNumberChanged={() => {
            setTries(tries + 1);
          }}
          onProblem={(reason) => {
            setProblem(reason);
            if (reason === 'number-not-checked') {
              setNow({
                practiceName: now.practiceName,
                person: now.person,
                phoneChanged: false,
              });
            }
          }}
          onSessionChanged={onSessionChanged}
        />
        {back}
      </>
    );
  }
  return (
    <>
      {about}
      {phoneWarning}
      <News
        takesFocus={recorded}
        text={t('reset.callCounts', { time: timeOf(callCountsUntil, i18n.language, timeZone) })}
      />
      <ResetForm
        place={{ practice, own: false }}
        person={now.person}
        onDone={onDone}
        onCallNeeded={(reason) => {
          setProblem(reason);
          setNow({
            practiceName: now.practiceName,
            person: now.person,
            phoneChanged: now.phoneChanged,
            ...(reason === 'call-needed' && { checkedPhone }),
          });
          // The checked number can be another one by now.
          setTries(tries + 1);
        }}
        onSessionChanged={onSessionChanged}
        onBack={onBack}
      />
    </>
  );
}

interface CallBeforeProps {
  practice: string;
  person: string;
  phone: string;
  onRecorded: (now: ResetOverview) => void;
  onNumberChanged: () => void;
  onProblem: (reason: 'not-found' | 'not-allowed' | 'number-not-checked') => void;
  onSessionChanged: () => void;
}

/** A call to the checked number, never to one that somebody gave in an email. */
function CallBefore(props: CallBeforeProps) {
  const { practice, person, phone } = props;
  const { onRecorded, onNumberChanged, onProblem, onSessionChanged } = props;
  const { t } = useTranslation();
  const [numberCalled, setNumberCalled] = useState('');
  const [confirmed, setConfirmed] = useState(false);
  const [wrong, setWrong] = useState<WrongCall[]>([]);
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState(false);

  async function send() {
    setBusy(true);
    setWrong([]);
    setFailed(false);
    const result = await recordResetCall(practice, person, { numberCalled, confirmed }).catch(
      () => 'problem' as const,
    );
    setBusy(false);
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (result === 'problem') {
      setFailed(true);
    } else if (typeof result === 'string') {
      onProblem(result);
    } else if ('wrong' in result) {
      setWrong(result.wrong);
      if (result.wrong.includes('NUMBER_DIFFERENT')) {
        // Perhaps another number is the checked one since this page was opened.
        onNumberChanged();
      }
    } else {
      onRecorded(result);
    }
  }

  // Of all the wrong ones, the first on the page takes the focus.
  const ofNumber = wrong.find((one) => one !== 'NOT_CONFIRMED');
  const ofTick = wrong.find((one) => one === 'NOT_CONFIRMED');
  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void send();
        }
      }}
    >
      <p>{t('reset.callHelp', { phone: groupPhone(phone) })}</p>
      <Field
        kind="phone"
        label={t('checks.numberCalled')}
        help={t('checks.numberCalledHelp')}
        autoComplete="off"
        value={numberCalled}
        onChange={setNumberCalled}
        problem={ofNumber && t(`reset.wrong.${ofNumber}`)}
      />
      <Tick
        label={t('reset.confirmed')}
        checked={confirmed}
        onChange={setConfirmed}
        problem={ofTick && t(`reset.wrong.${ofTick}`)}
        problemTakesFocus={!ofNumber}
      />
      <Problem takesFocus text={failed ? t('checks.problem') : undefined} />
      <MainButton label={t(busy ? 'checks.recording' : 'checks.record.CALL')} busy={busy} />
    </form>
  );
}
