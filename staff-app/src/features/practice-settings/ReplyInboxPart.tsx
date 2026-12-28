import { useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  confirmReplyInbox,
  findDetails,
  saveReplyInbox,
  sendAnotherCode,
  withdrawReplyInbox,
  type DetailsResult,
  type PracticeDetails,
} from '../../api/practiceDetails';
import { digitsOf } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { roundedUp, timeOf, TimeZone } from '../../shared/times';
import { News } from '../../shared/News';

interface ReplyInboxPartProps {
  practice: string;
  /**
   * Only while the Super Admin acts in it. No code leaves for a suspended practice, so nothing that
   * needs one is offered then.
   */
  helped?: 'active' | 'suspended';
  now: PracticeDetails;
  onChanged: (now: PracticeDetails) => void;
  onSessionChanged: () => void;
}

type Work = 'saving' | 'sending' | 'confirming' | 'withdrawing' | 'looking';

/** The address for replies: the one in use, and a new one until its code was entered. */
export function ReplyInboxPart(props: ReplyInboxPartProps) {
  const { practice, helped, now, onChanged, onSessionChanged } = props;
  const { replyInbox: inUse, newReplyInbox: waiting } = now;
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const [address, setAddress] = useState('');
  const [code, setCode] = useState('');
  /** The form for another address. After closing it, its button has the focus. */
  const [form, setForm] = useState<'open' | 'closed'>();
  const changing = form === 'open';
  const [wrong, setWrong] = useState<'email-wrong' | 'wrong-code'>();
  const [problem, setProblem] = useState<string>();
  const [news, setNews] = useState<string>();
  const [busy, setBusy] = useState<Work>();

  const time = (moment: Date | string) => timeOf(moment, i18n.language, timeZone);

  /**
   * @param done what to say when it worked
   */
  async function run(
    work: Work,
    answering: Promise<DetailsResult>,
    done: (now: PracticeDetails) => string | undefined,
  ) {
    setBusy(work);
    setWrong(undefined);
    setProblem(undefined);
    setNews(undefined);
    const answer = await answering.catch(() => undefined);
    switch (answer?.result) {
      case 'session-changed':
        onSessionChanged();
        break;
      case 'done':
        onChanged(answer.now);
        // Looking changes nothing, so what was typed stays.
        if (work !== 'looking') {
          setCode('');
          setAddress('');
          setForm(undefined);
        }
        setNews(done(answer.now));
        break;
      case 'code-limit':
        setProblem(t('settings.code-limit', { time: time(roundedUp(answer.nextAt)) }));
        break;
      case 'refused':
        await refused(answer.reason);
        break;
      case 'details-wrong':
      case undefined:
        setProblem(t('settings.problem'));
    }
    setBusy(undefined);
  }

  async function refused(reason: Extract<DetailsResult, { result: 'refused' }>['reason']) {
    switch (reason) {
      case 'email-wrong':
      case 'wrong-code':
        setWrong(reason);
        return;
      case 'code-too-old':
      case 'too-many-tries':
        setCode('');
        setProblem(t(`settings.${reason}`));
        await lookQuietly();
        return;
      case 'details-changed':
        setProblem(t('settings.inboxChanged'));
        await lookQuietly();
        return;
      case 'address-hopeless':
        setProblem(t('settings.address-hopeless'));
        await lookQuietly();
        return;
      case 'practice-suspended':
        setProblem(t(helped ? 'settings.inboxSuspended' : 'settings.practice-suspended'));
        return;
      default:
        setProblem(t('settings.problem'));
    }
  }

  /** What was refused is explained already, so only a good answer changes the page. */
  async function lookQuietly() {
    const found = await findDetails(practice, AbortSignal.timeout(20_000)).catch(() => undefined);
    if (found === 'session-changed') {
      onSessionChanged();
    } else if (found) {
      onChanged(found);
    }
  }

  async function look(): Promise<DetailsResult> {
    const found = await findDetails(practice, AbortSignal.timeout(20_000));
    return found === 'session-changed' ? { result: found } : { result: 'done', now: found };
  }

  /** What became of saving, sending or confirming. A code is announced only when one was sent. */
  function newsOf({ replyInbox, newReplyInbox }: PracticeDetails): string {
    if (waiting && replyInbox?.id === waiting.id) {
      return t('settings.confirmed', { address: waiting.address });
    }
    if (!newReplyInbox) {
      return t('settings.stays', { address: replyInbox?.address });
    }
    const { id, address, codesSent, codeWorksUntil } = newReplyInbox;
    if (id === waiting?.id && codesSent === waiting.codesSent && codeWorksUntil) {
      return t('settings.codeStillWorks', { address, time: time(codeWorksUntil) });
    }
    return t('settings.codeSent', { address });
  }

  const emailOf = (details: PracticeDetails) => {
    const state = details.newReplyInbox?.emailState;
    return state && t(`settings.emailState.${state}`);
  };
  const isHopeless = waiting?.emailState === 'NO_MAILBOX' || waiting?.emailState === 'COMPLAINT';
  const isBusy = busy !== undefined;
  const asksForAddress = changing || (!inUse && !waiting);
  const withdraw = waiting && (
    <TextButton
      label={t(busy === 'withdrawing' ? 'settings.withdrawing' : 'settings.withdraw')}
      busy={isBusy}
      onClick={() =>
        void run('withdrawing', withdrawReplyInbox(practice, waiting.id), () =>
          t('settings.withdrawn', { address: waiting.address }),
        )
      }
    />
  );
  if (helped === 'suspended') {
    return (
      <section className="grid gap-5">
        <h2 className="font-bold">{t('settings.replyInbox')}</h2>
        <p>{t('settings.inboxSuspended')}</p>
        {inUse && (
          <p className="wrap-anywhere">{t('settings.inUse', { address: inUse.address })}</p>
        )}
        <Problem takesFocus text={problem === t('settings.inboxSuspended') ? undefined : problem} />
        <News takesFocus text={news} />
        {waiting && (
          <p className="font-semibold wrap-anywhere">
            {t('settings.waiting', { address: waiting.address })}
          </p>
        )}
        {withdraw}
      </section>
    );
  }
  return (
    <section className="grid gap-5">
      <h2 className="font-bold">{t('settings.replyInbox')}</h2>
      <p>{t('settings.replyInboxHelp')}</p>
      {inUse && <p className="wrap-anywhere">{t('settings.inUse', { address: inUse.address })}</p>}
      <Problem takesFocus text={problem} />
      <News takesFocus text={news} />
      {waiting && (
        <form
          noValidate
          className="grid gap-5"
          onSubmit={(event) => {
            event.preventDefault();
            if (!isBusy) {
              void run(
                'confirming',
                confirmReplyInbox(practice, waiting.id, digitsOf(code)),
                newsOf,
              );
            }
          }}
        >
          <p className="font-semibold wrap-anywhere">
            {t('settings.waiting', { address: waiting.address })}
          </p>
          <p className="text-sm">
            {[
              emailOf(now),
              // Another code can't help then.
              isHopeless && waiting.codeState !== 'WORKS'
                ? undefined
                : waiting.codeState === 'WORKS' && waiting.codeWorksUntil
                  ? t('settings.codeState.WORKS', { time: time(waiting.codeWorksUntil) })
                  : waiting.codeState === 'TOO_MANY_TRIES'
                    ? t('settings.codeState.TOO_MANY_TRIES')
                    : t('settings.codeState.TOO_OLD'),
            ]
              .filter(Boolean)
              .join(' ')}
          </p>
          <Field
            kind="code"
            label={t('settings.code')}
            help={t('settings.codeHelp')}
            autoComplete="one-time-code"
            value={code}
            onChange={setCode}
            problem={wrong === 'wrong-code' ? t('settings.wrong-code') : undefined}
          />
          <MainButton
            label={t(busy === 'confirming' ? 'settings.confirming' : 'settings.confirm')}
            busy={isBusy}
          />
          {!isHopeless && (
            <TextButton
              label={t(busy === 'sending' ? 'settings.sending' : 'settings.anotherCode')}
              busy={isBusy}
              onClick={() => void run('sending', sendAnotherCode(practice, waiting), newsOf)}
            />
          )}
          <TextButton
            label={t(busy === 'looking' ? 'settings.looking' : 'settings.look')}
            busy={isBusy}
            onClick={() =>
              void run('looking', look(), (found) => emailOf(found) ?? t('settings.looked'))
            }
          />
          {withdraw}
        </form>
      )}
      {asksForAddress ? (
        <form
          noValidate
          className="grid gap-5"
          onSubmit={(event) => {
            event.preventDefault();
            if (!isBusy) {
              const seen = (waiting ?? inUse)?.id;
              void run('saving', saveReplyInbox(practice, address, seen), newsOf);
            }
          }}
        >
          <Field
            startsWithFocus={changing}
            label={t('settings.address')}
            help={t('settings.addressHelp')}
            autoComplete="off"
            value={address}
            onChange={setAddress}
            problem={wrong === 'email-wrong' ? t('settings.email-wrong') : undefined}
          />
          <MainButton
            label={t(busy === 'saving' ? 'settings.sending' : 'settings.sendCode')}
            busy={isBusy}
          />
          {changing && (
            <TextButton
              label={t('settings.closeForm')}
              busy={isBusy}
              onClick={() => {
                setAddress('');
                setWrong(undefined);
                setProblem(undefined);
                setForm('closed');
              }}
            />
          )}
        </form>
      ) : (
        <TextButton
          startsWithFocus={form === 'closed'}
          label={t('settings.anotherAddress')}
          busy={isBusy}
          onClick={() => {
            setNews(undefined);
            setForm('open');
          }}
        />
      )}
    </section>
  );
}
