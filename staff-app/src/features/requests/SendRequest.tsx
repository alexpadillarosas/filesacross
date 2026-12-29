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
import { MissingForOne } from './Missing';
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
  /** What this person chose for it. Until then, it is what somebody chose the last time. */
  const [chosen, setChosen] = useState<boolean>();
  const [busy, setBusy] = useState<'send' | 'undo'>();
  const [outcome, setOutcome] = useState<Outcome>();
  /** The version of the sending that this person undid. */
  const [undone, setUndone] = useState<number>();
  /** Until the page shows it. */
  const [hasSent, setHasSent] = useState(false);
  const seconds = useLeaving(request, reload, onChanged);
  const { sending, sent } = request;
  const pending = sending?.pending;
  /** The page doesn't know yet that it was undone. */
  const isUndone = pending !== undefined && sending?.version === undone;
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
    setUndone(undefined);
  }
  const phase = isUndone
    ? 'undone'
    : pending
      ? 'pending'
      : sending
        ? 'ready'
        : sent
          ? 'sent'
          : wasPending
            ? 'ended'
            : 'nothing';
  const title = useKeptFocus(phase);
  if (phase === 'nothing' && !outcome) {
    return null;
  }

  async function press(what: 'send' | 'undo', shown: RequestSending) {
    const { version, address } = shown;
    setBusy(what);
    setOutcome(undefined);
    setUndone(undefined);
    setHasSent(false);
    const answer = await (
      what === 'undo'
        ? undoSending(practice, request.id, email, version)
        : sendRequest(practice, request.id, email, {
            address: address ?? '',
            urgent: chosen ?? shown.urgent,
            version,
          })
    ).catch(() => ({ result: 'failed' }) as const);
    setBusy(undefined);
    if (answer.result === 'done') {
      if (what === 'undo') {
        setUndone(version);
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
        {t(phase === 'ready' ? 'sending.title' : 'sending.sentTitle')}
      </h2>
      <News
        text={
          phase === 'pending'
            ? t('sending.pending')
            : sending && undone !== undefined
              ? t('sending.done.undone')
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
      {sending && phase === 'ready' && (
        <Ready
          {...{ practice, email, request, sending }}
          urgent={chosen ?? sending.urgent}
          busy={busy !== undefined || (hasSent && reload === 'loading')}
          onUrgent={setChosen}
          onSend={() => void press('send', sending)}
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
      {phase === 'sent' && <SentFacts request={request} />}
    </section>
  );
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
  urgent: boolean;
  busy: boolean;
  onUrgent: (urgent: boolean) => void;
  onSend: () => void;
}

/** To whom it goes, before anything goes. */
function Ready(props: ReadyProps) {
  const { practice, email, request, sending, urgent, busy, onUrgent, onSend } = props;
  const { t, i18n } = useTranslation();
  const dateText = useDateText();
  const { address, notSent, others } = sending;
  // The page can be older than that, and the line about it says more.
  const isStopped = useNewRequestsStopped();
  const missing = isStopped
    ? sending.missing.filter((one) => one !== 'PRODUCT_OFF')
    : sending.missing;
  const { name, suburb, state } = request.oldPractice;
  return (
    <>
      {notSent && i18n.exists(`missing.why.${notSent}`) && (
        <p role="alert" className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t('sending.notSent', { why: t(`missing.why.${notSent}`) })}
        </p>
      )}
      <dl className="grid gap-2">
        <Detail label={t('sending.to')}>{t('directory.place', { name, suburb, state })}</Detail>
        {address && <Detail label={t('sending.address')}>{address}</Detail>}
      </dl>
      <NoNewRequests />
      <MissingForOne practice={practice} email={email} request={request} reasons={missing} />
      {missing.length === 0 && address && !isStopped && (
        <form
          noValidate
          className="grid w-full gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (!busy) {
              onSend();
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
          <p>{t('sending.help')}</p>
          <Tick
            label={t('sending.urgent')}
            help={t('sending.urgentHelp')}
            checked={urgent}
            readOnly={busy}
            onChange={onUrgent}
          />
          <div className="justify-self-start">
            <MainButton label={t(busy ? 'sending.busy' : 'sending.send')} busy={busy} />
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
  FAILED: 'FAILED',
} as const;

function SentFacts({ request }: { request: OpenedRequest }) {
  const { t, i18n } = useTranslation();
  const { sent, status, oldPractice } = request;
  if (!sent) {
    return null;
  }
  const { address, urgent, emailState } = sent;
  const why = status === 'SENT' && emailState in TO_PHONE;
  return (
    <>
      <dl className="grid gap-2">
        <Detail label={t('sending.sentTo')}>{address}</Detail>
        <Detail label={t('sending.urgentIs')}>{t(urgent ? 'request.yes' : 'request.no')}</Detail>
        {i18n.exists(`sending.email.${emailState}`) && (
          <Detail label={t('sending.emailIs')}>{t(`sending.email.${emailState}`)}</Detail>
        )}
      </dl>
      {why && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(`sending.phone.${TO_PHONE[emailState as keyof typeof TO_PHONE]}`, {
            phone: groupPhone(oldPractice.phone),
          })}
        </p>
      )}
    </>
  );
}
