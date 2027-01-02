import { useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenedRequest } from '../../api/requests';
import { reopenRequest, type ReopenResult } from '../../api/requestStops';
import { longDate } from '../../shared/dates';
import { LINK } from '../../shared/link';
import { News } from '../../shared/News';
import { NoNewRequests, useNewRequestsStopped } from '../../shared/NoNewRequests';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { wasSent } from './StopSent';
import type { Reload } from './WhoSigned';
import { WithoutNames } from './withoutNames';

interface ReopenRequestProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Refusal = Exclude<ReopenResult, 'done'> | 'failed';

/** After these, the same button can be pressed again. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** What this person reads about the last press, for as long as it is about what the page shows. */
interface Said {
  /** Without it, the Request was opened. */
  why?: Refusal;
  /** How the Request stood then. */
  on: OpenedRequest;
  /** Whether the page still loads what this press led to. */
  waits: boolean;
}

/** Nobody closed, sent or opened it since, or pressed "Send". */
const isSame = (one: OpenedRequest, other: OpenedRequest) =>
  one.status === other.status &&
  one.since === other.since &&
  one.sending?.version === other.sending?.version;

/** What is still true of it when the page shows something newer. */
function stillSaid(said: Said, now: OpenedRequest): Said | undefined {
  if (now === said.on || isSame(said.on, now)) {
    return said;
  }
  const isOfPress = said.why !== undefined || now.status !== 'CLOSED';
  return said.waits && isOfPress ? { ...said, on: now, waits: false } : undefined;
}

/** Whether a closed Request can be opened again, and what to do when it can't. */
export function ReopenRequest(props: ReopenRequestProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<Said>();
  const still = said && stillSaid(said, request);
  if (still !== said) {
    setSaid(still);
  }
  const isDone = still !== undefined && still.why === undefined;
  const refusal = still?.why;
  // The server sends null for what there isn't.
  const reopening = isDone ? undefined : (request.reopening ?? undefined);

  async function reopen() {
    setBusy(true);
    setSaid(undefined);
    const answer = await reopenRequest(practice, request.id, email, request.since).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      setSaid({ on: request, waits: true });
      onChanged();
    } else if (answer === 'session-changed') {
      setSaid({ why: answer, on: request, waits: false });
      onSessionChanged();
    } else {
      const waits = !CAN_REPEAT.includes(answer);
      setSaid({ why: answer, on: request, waits });
      if (waits) {
        onChanged();
      }
    }
  }

  if (!reopening && !still) {
    return null;
  }
  return (
    <section className="grid justify-items-start gap-3">
      <News
        takesFocus
        text={isDone ? t(wasSent(request) ? 'reopen.doneSent' : 'reopen.done') : undefined}
      />
      {reopening && (
        <h2 className="text-lg font-bold">
          {t(reopening.to ? 'reopen.title' : 'reopen.cannotTitle')}
        </h2>
      )}
      <Problem takesFocus text={refusal && t(`reopen.refused.${refusal}`)} />
      {still && reload === 'failed' && (
        <>
          <Problem text={t('reopen.notLoaded')} />
          <TextButton label={t('reopen.again')} onClick={onChanged} />
        </>
      )}
      {reopening?.to && (
        <>
          <WhatItDoes request={request} reopening={reopening} />
          <NoNewRequests />
          {!isStopped && (
            <>
              <p>{t('reopen.withdraw')}</p>
              <TextButton
                label={t(busy ? 'reopen.busy' : 'reopen.open')}
                busy={busy}
                onClick={() => void reopen()}
              />
            </>
          )}
        </>
      )}
      {reopening && !reopening.to && (
        <WhyNot practice={practice} email={email} request={request} reopening={reopening} />
      )}
    </section>
  );
}

type Reopening = NonNullable<OpenedRequest['reopening']>;

interface ReopeningProps {
  request: OpenedRequest;
  reopening: Reopening;
}

/** To which step it goes back, until when that works, and that nothing is sent by it. */
function WhatItDoes({ request, reopening }: ReopeningProps) {
  const { t, i18n } = useTranslation();
  const areHidden = useContext(WithoutNames) !== undefined;
  const { to, day, othersWait } = reopening;
  const isUnsigned = to === 'WAITING_FOR_SIGNATURE';
  const until = { day: day ? longDate(day, i18n.language) : '' };
  const warning =
    request.closedChoice === 'NOT_BELIEVED'
      ? 'reopen.notBelieved'
      : request.closedChoice === 'WRONG_DETAILS'
        ? 'reopen.wrongDetails'
        : undefined;
  return (
    <>
      {/* The reason of whoever closed it is hidden with the names. */}
      {!areHidden && warning && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t(warning)}</p>
      )}
      {isUnsigned ? (
        <>
          <p>{day ? t('reopen.toSign', until) : t('reopen.toSignNoDay')}</p>
          {othersWait && <p>{t('reopen.othersWait')}</p>}
        </>
      ) : (
        <>
          <p>{t(to === 'READY_TO_SEND' ? 'reopen.toSend' : 'reopen.toCheck', until)}</p>
          <p>{t(request.sent ? 'reopen.oldLink' : 'reopen.nothingSent')}</p>
        </>
      )}
    </>
  );
}

/** Without a way back, a new one begins with what is there already. */
function WhyNot(props: ReopeningProps & { practice: string; email: string }) {
  const { practice, email, request, reopening } = props;
  const { t, i18n } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const { why = 'UNKNOWN', day, other, otherReference } = reopening;
  const { oldPractice, pack } = request;
  const until = { day: day ? longDate(day, i18n.language) : '' };
  return (
    <>
      <p>
        {i18n.exists(`reopen.why.${why}`) ? t(`reopen.why.${why}`, until) : t('reopen.why.UNKNOWN')}
      </p>
      {day && why !== 'SIGNATURE_TOO_OLD' && <p>{t('reopen.deleted', until)}</p>}
      {other ? (
        <Link to={`/requests/${other}`} className={LINK}>
          {t('reopen.other', { reference: otherReference })}
        </Link>
      ) : (
        <>
          <NoNewRequests />
          {!isStopped && (
            <>
              <Link
                to={`/prepare/${pack}/another`}
                state={{ oldPractice: { entry: oldPractice, practice, email } }}
                className={LINK}
              >
                {t('reopen.new')}
              </Link>
              <p className="text-soft">
                {t(oldPractice.rejected ? 'reopen.newHelpRejected' : 'reopen.newHelp')}
              </p>
            </>
          )}
        </>
      )}
    </>
  );
}
