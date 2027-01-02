import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenedRequest } from '../../api/requests';
import {
  sendRequest,
  undoSending,
  type RequestSending,
  type SendingResult,
} from '../../api/sendings';
import { longDate, longDateWithWeekday } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { NoNewRequests, useNewRequestsStopped } from '../../shared/NoNewRequests';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { useDateText } from '../../shared/useDateText';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { AddressNews } from './AddressNews';
import { MissingForOne, useReasonText } from './Missing';
import { PauseReminders } from './PauseReminders';
import { RemindersSoFar } from './RemindersSoFar';
import { ifTooLate, useWhenItCloses } from './round';
import { useLeaving } from './useLeaving';
import type { Reload } from './WhoSigned';

interface SendRequestProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Outcome =
  Exclude<SendingResult, { result: 'done' | 'session-changed' }> | { result: 'failed' };

/** Whatever the page showed is still so after these. */
const NOTHING_NEW: readonly Outcome['result'][] = ['temporarily-unavailable', 'limit'];

/** "Send", the seconds in which it can be undone, and what became of it. */
export function SendRequest(props: SendRequestProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('sending.limit');
  /**
   * Which sending the page is about: the first one, the next one, or the one after this answer. What was done for
   * another one says nothing about it, also when the page stays open.
   */
  const times = request.sent ? request.sent.earlier.length + 1 : 0;
  const about = `${request.status ?? ''} ${request.answers[0]?.id ?? ''} ${times}`;
  /** What this person chose for it. Until then, it is what somebody chose the last time. */
  const [choice, setChoice] = useState<{ about: string; urgent: boolean }>();
  const chosen = choice?.about === about ? choice.urgent : undefined;
  const [busy, setBusy] = useState<'send' | 'undo'>();
  const [outcome, setOutcome] = useState<Outcome>();
  /** The version of the sending that this person undid. */
  const [undid, setUndid] = useState<{ about: string; version: number }>();
  const undone = undid?.about === about ? undid.version : undefined;
  /** Until the page shows it. */
  const [hasSent, setHasSent] = useState(false);
  const seconds = useLeaving(request, reload, onChanged);
  const { sending, sent } = request;
  const pending = sending?.pending;
  /** What the Old Practice had before is over: it refused, or its address isn't the same now. */
  const isAgain = request.status !== 'READY_TO_SEND';
  const canBeSentNow = sending?.missing.length === 0;
  /** The page doesn't know yet that it was undone. */
  const isUndone = pending !== undefined && sending?.version === undone;
  useWhenItCloses(request, () => {
    setOutcome(ifTooLate);
  });
  const [wasPending, setWasPending] = useState(false);
  if (pending && !wasPending) {
    setWasPending(true);
  }
  if (sending && !pending && wasPending) {
    setWasPending(false);
  }
  if (pending && hasSent) {
    setHasSent(false);
  }
  if (pending && !isUndone && undone !== undefined) {
    // Somebody sent it again since then.
    setUndid(undefined);
  }
  const phase = isUndone
    ? 'undone'
    : pending
      ? 'pending'
      : sending
        ? 'ready'
        : sent && !(wasPending && hasEndedBefore(request))
          ? 'sent'
          : wasPending
            ? 'ended'
            : 'nothing';
  const title = useKeptFocus(phase);
  if (phase === 'nothing' && !outcome) {
    return null;
  }

  async function press(what: 'send' | 'undo', shown: RequestSending, staying?: string) {
    const { version, address } = shown;
    setBusy(what);
    setOutcome(undefined);
    setUndid(undefined);
    setHasSent(false);
    const answer = await (
      what === 'undo'
        ? undoSending(practice, request.id, email, version)
        : sendRequest(
            practice,
            request.id,
            email,
            {
              address: address ?? '',
              urgent: chosen ?? shown.urgent,
              version,
              ...(staying && { staying }),
            },
            isAgain,
          )
    ).catch(() => ({ result: 'failed' }) as const);
    setBusy(undefined);
    if (answer.result === 'done') {
      if (what === 'undo') {
        setUndid({ about, version });
      } else {
        setHasSent(true);
      }
      onChanged();
      return;
    }
    if (answer.result === 'session-changed') {
      setOutcome({ result: 'failed' });
      onSessionChanged();
      return;
    }
    setOutcome(answer);
    if (!NOTHING_NEW.includes(answer.result)) {
      onChanged();
    }
  }

  const problem =
    outcome &&
    (outcome.result === 'limit' ? limitText(outcome) : t(`sending.refused.${outcome.result}`));
  return (
    <section className="grid justify-items-start gap-3">
      <h2 ref={title} tabIndex={-1} className="text-lg font-bold">
        {t(
          phase !== 'ready'
            ? 'sending.sentTitle'
            : !isAgain
              ? 'sending.title'
              : canBeSentNow || request.status === 'REFUSED'
                ? 'sending.titleAgain'
                : 'sending.sentTitle',
        )}
      </h2>
      <News
        text={
          phase === 'pending'
            ? t('sending.pending')
            : sending && undone !== undefined
              ? t(isAgain ? 'sending.done.undoneAgain' : 'sending.done.undone')
              : phase === 'sent' && wasPending
                ? t('sending.done.sent')
                : phase === 'ended'
                  ? t('sending.done.ended')
                  : undefined
        }
      />
      <Problem takesFocus text={problem} />
      {(outcome ?? undone ?? (hasSent || seconds === 0)) && reload === 'failed' && (
        <>
          <Problem text={t('sending.notLoaded')} />
          <TextButton label={t('sending.again')} onClick={onChanged} />
        </>
      )}
      {phase === 'ready' && sent?.addressNews && <SentFacts {...props} />}
      {sending && phase === 'ready' && (
        <Ready
          {...{ practice, email, request, sending, isAgain }}
          urgent={chosen ?? sending.urgent}
          busy={busy !== undefined || (hasSent && reload === 'loading')}
          onUrgent={(urgent) => {
            setChoice({ about, urgent });
          }}
          onSend={(staying) => void press('send', sending, staying)}
        />
      )}
      {sending && pending && phase === 'pending' && (
        <>
          {/* A screen reader would say every second. */}
          <p aria-hidden="true" className="text-2xl font-bold tabular-nums">
            {seconds ? t('sending.seconds', { count: seconds }) : t('sending.leaving')}
          </p>
          <dl className="grid gap-2">
            <Detail label={t('sending.to')}>{pending.address}</Detail>
            <Detail label={t('sending.urgentIs')}>
              {t(sending.urgent ? 'request.yes' : 'request.no')}
            </Detail>
            {pending.by && <Detail label={t('sending.pressedBy')}>{pending.by}</Detail>}
          </dl>
          <TextButton
            label={t(busy ? 'sending.busy' : 'sending.undo')}
            busy={busy !== undefined}
            onClick={() => void press('undo', sending)}
          />
        </>
      )}
      {phase === 'sent' && <SentFacts {...props} />}
      {(phase === 'sent' || phase === 'ready') && <Earlier sendings={sent?.earlier ?? []} />}
    </section>
  );
}

/**
 * Whether it was closed before the sending that waited could leave. Where it went the time before
 * is no answer to that, but the History is, which has the newest first.
 */
function hasEndedBefore({ status, history }: OpenedRequest) {
  const pressed = history.findIndex(({ event }) => event === 'SENDING_STARTED');
  const left = history.findIndex(({ to }) => to === 'SENT');
  return status === 'CLOSED' && pressed !== -1 && (left === -1 || pressed < left);
}

/**
 * The button that had the focus goes when it was pressed, and also by itself when the seconds are
 * over. Then the title gets the focus, and not another button, because a second press would do the
 * opposite of the first. Whoever is somewhere else on the page stays there.
 */
function useKeptFocus(phase: string) {
  const title = useRef<HTMLHeadingElement>(null);
  const wasInside = useRef(false);
  useLayoutEffect(() => {
    const note = () => {
      const now = document.activeElement;
      if (now && now !== document.body) {
        wasInside.current = title.current?.parentElement?.contains(now) ?? false;
      }
    };
    note();
    document.addEventListener('focusin', note);
    return () => {
      document.removeEventListener('focusin', note);
    };
  }, []);
  useLayoutEffect(() => {
    if (wasInside.current && document.activeElement === document.body) {
      title.current?.focus();
    }
  }, [phase]);
  return title;
}

interface ReadyProps {
  practice: string;
  email: string;
  request: OpenedRequest;
  sending: RequestSending;
  isAgain: boolean;
  urgent: boolean;
  busy: boolean;
  onUrgent: (urgent: boolean) => void;
  /** With the entry of the Old Practice, when somebody confirmed that the form has another name. */
  onSend: (staying?: string) => void;
}

/** To whom it goes, before anything goes. */
function Ready(props: ReadyProps) {
  const { practice, email, request, sending, isAgain, urgent, busy, onUrgent, onSend } = props;
  const { t, i18n } = useTranslation();
  const dateText = useDateText();
  const reasonText = useReasonText(request);
  const { address, confirmedOn, notSent, others } = sending;
  // The page can be older than that, and the line about it says more.
  const isNewStopped = useNewRequestsStopped();
  // One that was sent before is open already, so it can still be sent again.
  const isStopped = isNewStopped && !isAgain;
  const missing = isStopped
    ? sending.missing.filter((one) => one !== 'PRODUCT_OFF')
    : sending.missing;
  const { id, name, suburb } = request.oldPractice;
  const place = t('directory.place', request.oldPractice);
  /** That is D-88, open: before it is sent the first time. The server asks for it too. */
  const onForm = isAgain ? undefined : request.namedAs;
  const [hasSeenBoth, setHasSeenBoth] = useState(false);
  const [asksForBoth, setAsksForBoth] = useState(false);
  return (
    <>
      {notSent && i18n.exists(`missing.why.${notSent}`) && (
        <p role="alert" className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t('sending.notSent', { why: reasonText(notSent) })}
        </p>
      )}
      <dl className="grid gap-2">
        <Detail label={t('sending.to')}>{place}</Detail>
        {address && <Detail label={t('sending.address')}>{address}</Detail>}
        {confirmedOn && (
          <Detail label={t('sending.confirmedOn')}>{longDate(confirmedOn, i18n.language)}</Detail>
        )}
      </dl>
      {isStopped && <NoNewRequests />}
      <MissingForOne practice={practice} email={email} request={request} reasons={missing} />
      {missing.length === 0 && address && !isStopped && (
        <form
          noValidate
          className="grid w-full gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (busy) {
              return;
            }
            if (onForm && !hasSeenBoth) {
              setAsksForBoth(true);
            } else {
              onSend(onForm && id);
            }
          }}
        >
          {others.length > 0 && (
            <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
              <p>{t('sending.others')}</p>
              <ul className="grid gap-1">
                {others.map(({ id, reference, preparedAt }) => (
                  <li key={id}>
                    <Link
                      to={`/requests/${id}`}
                      target="_blank"
                      rel="noopener"
                      className="rounded underline"
                    >
                      {t('sending.other', { reference, date: dateText(preparedAt) })}
                    </Link>
                  </li>
                ))}
              </ul>
            </div>
          )}
          {onForm && (
            <div className="grid gap-3 rounded-xl border border-line px-4 py-3">
              <p>{t('sending.otherName', { old: t('directory.place', onForm), staying: place })}</p>
              <Tick
                label={t('sending.seenBoth', { staying: name, suburb })}
                checked={hasSeenBoth}
                readOnly={busy}
                problem={asksForBoth && !hasSeenBoth ? t('sending.seenBothMissing') : undefined}
                onChange={setHasSeenBoth}
              />
            </div>
          )}
          {/* One that was opened again goes its first way, but the Old Practice had a link before. */}
          <p>{t(isAgain || request.sent ? 'sending.helpAgain' : 'sending.help')}</p>
          {isAgain && sending.deletesUnsentFiles && <p>{t('sending.deletesUnsent')}</p>}
          <Tick
            label={t('sending.urgent')}
            help={t('sending.urgentHelp')}
            checked={urgent}
            readOnly={busy}
            onChange={onUrgent}
          />
          <div className="justify-self-start">
            <MainButton
              label={t(busy ? 'sending.busy' : isAgain ? 'sending.sendAgain' : 'sending.send')}
              busy={busy}
            />
          </div>
        </form>
      )}
    </>
  );
}

/** What somebody must do by phone. The others need nothing. */
const TO_PHONE = {
  RETURNED: 'RETURNED',
  NO_MAILBOX: 'RETURNED',
  COMPLAINT: 'COMPLAINT',
  NOT_TRIED: 'NOT_TRIED',
  FAILED: 'FAILED',
} as const;

/** These say themselves that nobody can send to the address. */
const STOPPING: readonly string[] = ['RETURNED', 'NO_MAILBOX', 'COMPLAINT'];

function SentFacts(props: SendRequestProps) {
  const { request } = props;
  const { t, i18n } = useTranslation();
  const { sent, status, oldPractice } = request;
  if (!sent) {
    return null;
  }
  const { address, urgent, emailState, remindedOn, addressNews } = sent;
  const isStopped = addressNews === 'STOPPED';
  // Once the address is another one, or confirmed again, the old email is no reason to phone.
  const why = status === 'SENT' && emailState in TO_PHONE && (!addressNews || isStopped);
  return (
    <>
      <dl className="grid gap-2">
        <Detail label={t('sending.sentTo')}>{address}</Detail>
        <Detail label={t('sending.urgentIs')}>{t(urgent ? 'request.yes' : 'request.no')}</Detail>
        {i18n.exists(`sending.email.${emailState}`) && (
          <Detail label={t('sending.emailIs')}>{t(`sending.email.${emailState}`)}</Detail>
        )}
      </dl>
      {remindedOn && (
        <p>
          {t('sending.firstNeverArrived', { day: longDateWithWeekday(remindedOn, i18n.language) })}
        </p>
      )}
      {why && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(`sending.phone.${TO_PHONE[emailState as keyof typeof TO_PHONE]}`, {
            phone: groupPhone(oldPractice.phone),
          })}
        </p>
      )}
      {!(why && isStopped && STOPPING.includes(emailState)) && <AddressNews request={request} />}
      <RemindersSoFar request={request} />
      <PauseReminders {...props} />
    </>
  );
}

/** Where it went the other times, and what became of each email. The newest is first. */
function Earlier({ sendings }: { sendings: NonNullable<OpenedRequest['sent']>['earlier'] }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  if (sendings.length === 0) {
    return null;
  }
  return (
    <details className="w-full">
      <summary className="cursor-pointer rounded font-semibold">
        {t('sending.earlier', { count: sendings.length })}
      </summary>
      <ul className="grid gap-3 pt-3">
        {sendings.map(({ address, at, emailState }) => (
          <li key={at} className="rounded-xl border border-line px-4 py-3">
            <dl className="grid gap-2">
              <Detail label={t('sending.sentTo')}>{address}</Detail>
              <Detail label={t('sending.sentOn')}>{momentText(at)}</Detail>
              {(!emailState || i18n.exists(`sending.email.${emailState}`)) && (
                <Detail label={t('sending.emailIs')}>
                  {t(emailState ? `sending.email.${emailState}` : 'sending.notLeft')}
                </Detail>
              )}
            </dl>
          </li>
        ))}
      </ul>
    </details>
  );
}
