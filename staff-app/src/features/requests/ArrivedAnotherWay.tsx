import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { recordArrival, ROUTES, type ArrivalResult, type Route } from '../../api/requestArrivals';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { heading, isFocusLost } from '../../shared/focus';
import { isolated } from '../../shared/isolated';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { ArrivalQuestion } from './ArrivalQuestion';
import type { Reload } from './WhoSigned';

interface ArrivedAnotherWayProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Refusal = Exclude<ArrivalResult, 'done' | 'session-changed'> | 'failed';

/** After these, the same question can be answered again as it is. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** What came of a press whose question is closed, with what the page showed then. */
interface Outcome {
  result: 'done' | Refusal;
  route: Route;
  shown: string;
  /** What the page shows since it was loaded again. */
  since?: string;
}

/** Another status, or the same one again later. */
const momentOf = ({ status, since }: OpenedRequest) => `${status ?? ''} ${since}`;

/** Until the page is loaded again, and then only as long as what it is about is still so. */
function isStillSo(outcome: Outcome, request: OpenedRequest, reload: Reload): boolean {
  const { result, route, shown, since } = outcome;
  const now = momentOf(request);
  if (reload !== undefined) {
    return since === undefined || now === since;
  }
  const { status, arriving, otherArrival } = request;
  if (otherArrival) {
    return result === 'request-changed' && otherArrival.route !== route && now === (since ?? now);
  }
  switch (result) {
    case 'done':
      return now === shown;
    case 'request-received':
      return status === 'RECEIVED';
    case 'files-held':
      return arriving?.heldUntil !== undefined;
    default:
      return since === undefined || now === since;
  }
}

/**
 * The Record came without us, such as by post. That completes the Request, and nobody can undo it, so a
 * question comes first. It never says whose the Request is.
 */
export function ArrivedAnotherWay(props: ArrivedAnotherWayProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  /** As it was then: whoever answers has read about that one. */
  const [asked, setAsked] = useState<OpenedRequest>();
  const [route, setRoute] = useState<Route | ''>('');
  const [isMissing, setMissing] = useState(false);
  const [busy, setBusy] = useState(false);
  /** Said in the question, which stays open. */
  const [failure, setFailure] = useState<Refusal>();
  const [outcome, setOutcome] = useState<Outcome>();
  /** The button is there again, and gets the focus back. */
  const [isBack, setBack] = useState(false);
  const place = useRef<HTMLDivElement>(null);
  const wasOpen = useRef(false);
  const { arriving, otherArrival } = request;
  const hasArrived = otherArrival !== undefined;
  const canRecord = arriving !== undefined && arriving.heldUntil === undefined;
  if (asked && !canRecord) {
    // It ended, arrived or has files meanwhile, so there is nothing left to ask.
    setAsked(undefined);
    setRoute('');
    setMissing(false);
    setFailure(undefined);
  }
  if (outcome && !isStillSo(outcome, request, reload)) {
    setOutcome(undefined);
  } else if (outcome && reload === undefined && outcome.since === undefined) {
    setOutcome({ ...outcome, since: momentOf(request) });
  }
  const isOpen = asked !== undefined;
  const isSaid = hasArrived || outcome?.result === 'done';
  useLayoutEffect(() => {
    // What was pressed is gone. Whoever is somewhere else meanwhile stays there.
    if (wasOpen.current && !isOpen && isFocusLost()) {
      (isSaid ? place.current : heading())?.focus();
    }
    wasOpen.current = isOpen;
  }, [isOpen, isSaid]);

  async function record(about: OpenedRequest) {
    setFailure(undefined);
    if (route === '') {
      setMissing(true);
      return;
    }
    setBusy(true);
    const answer = await recordArrival(practice, about, email, route).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'session-changed') {
      setFailure('failed');
      onSessionChanged();
    } else if (answer !== 'done' && CAN_REPEAT.includes(answer)) {
      // It is shown nowhere when the question was closed meanwhile.
      setFailure(answer);
    } else {
      // What the question said may not be true any more. A route that was refused stays.
      setOutcome({ result: answer, route, shown: momentOf(about) });
      setAsked(undefined);
      if (answer === 'done') {
        setRoute('');
      }
      onChanged();
    }
  }

  const refusal = outcome && outcome.result !== 'done' ? outcome.result : undefined;
  if (!isSaid && !asked && !arriving && !refusal) {
    return null;
  }
  let problem = !hasArrived && refusal ? t(`arrived.refused.${refusal}`) : undefined;
  if (otherArrival && refusal === 'request-changed' && otherArrival.route !== outcome?.route) {
    problem = t('arrived.refused.otherRoute', {
      route: t(`arrived.route.${knownRoute(otherArrival.route)}`),
    });
  } else if (refusal === 'request-changed' && reload === undefined && !canRecord) {
    problem = t('arrived.refused.tooLate');
  }
  return (
    <section className="grid justify-items-start gap-3">
      {(isSaid || (arriving?.heldUntil !== undefined && !asked)) && (
        <h2 className="text-lg font-bold">{t('arrived.title')}</h2>
      )}
      {/* It is there before it says something, so that it is read aloud. */}
      <div
        ref={place}
        tabIndex={-1}
        aria-live="polite"
        className={isSaid ? 'grid gap-1 rounded-xl bg-okbg px-4 py-3 text-ok' : 'sr-only'}
      >
        {isSaid && (otherArrival ? <HowItArrived of={otherArrival} /> : t('arrived.done'))}
      </div>
      {hasArrived && <WhatBecameOfIt request={request} />}
      {asked ? (
        <ArrivalQuestion
          request={asked}
          route={route}
          isMissing={isMissing}
          problem={failure && t(`arrived.refused.${failure}`)}
          busy={busy}
          onRoute={(value) => {
            setRoute(value);
            setMissing(false);
          }}
          onRecord={() => void record(asked)}
          onBack={() => {
            setBack(true);
            setAsked(undefined);
            setRoute('');
            setMissing(false);
            setFailure(undefined);
          }}
        />
      ) : (
        <>
          <Problem takesFocus text={problem} />
          {outcome && reload === 'failed' && (
            <>
              <Problem text={t('stop.notLoaded')} />
              <TextButton label={t('stop.again')} onClick={onChanged} />
            </>
          )}
          {arriving &&
            !isSaid &&
            (arriving.heldUntil === undefined ? (
              <>
                <p className="text-soft">{t('arrived.help')}</p>
                <TextButton
                  label={t('arrived.title')}
                  startsWithFocus={isBack}
                  onClick={() => {
                    setAsked(request);
                    setBack(false);
                    setMissing(false);
                    setFailure(undefined);
                    setOutcome(undefined);
                  }}
                />
              </>
            ) : (
              <Held request={request} day={longDate(arriving.heldUntil, i18n.language)} />
            ))}
        </>
      )}
    </section>
  );
}

/** Why nobody can record it yet, and what goes on meanwhile. */
function Held({ request, day }: { request: OpenedRequest; day: string }) {
  const { t } = useTranslation();
  const name = isolated(request.oldPractice.name);
  const reminders = request.sent?.reminders;
  const hasReminders = Boolean(reminders?.nextOn) && !reminders?.why && !reminders?.pausedUntil;
  return (
    <>
      <p>{t('arrived.held', { day })}</p>
      {reminders?.linkWorks && (
        <p>
          {t('arrived.heldLink', { name })}
          {hasReminders && ` ${t('arrived.heldReminders', { name })}`}
          {hasReminders && reminders.firstDay && reminders.lastDay && ` ${t('arrived.heldPause')}`}
        </p>
      )}
    </>
  );
}

/** One that only a later server knows is another way. */
const knownRoute = (route: Route | undefined): Route =>
  ROUTES.find((one) => one === route) ?? 'OTHER';

function HowItArrived({ of }: { of: NonNullable<OpenedRequest['otherArrival']> }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const moment = momentText(of.at);
  return (
    <>
      <p>{t(`arrived.how.${knownRoute(of.route)}`)}</p>
      <p>
        {of.by === undefined
          ? t('arrived.recorded', { moment })
          : t('arrived.recordedBy', { person: isolated(of.by), moment })}
      </p>
    </>
  );
}

/** What it deleted, and whether the Old Practice has heard of it. If not, somebody must phone. */
function WhatBecameOfIt({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { told, filesDeleted, oldPractice, otherArrival } = request;
  const mustPhone = told === 'NOT_TOLD' || told === 'UNSURE';
  return (
    <>
      {filesDeleted && <p>{t('stop.filesDeleted')}</p>}
      {told && (
        // An end before it can be what the Old Practice was told, or somebody had to.
        <p className={mustPhone ? 'font-semibold' : undefined}>
          {t(`${otherArrival?.toldOfEnd ? 'stop.told' : 'arrived.told'}.${told}`, {
            name: isolated(oldPractice.name),
            phone: groupPhone(oldPractice.phone),
          })}
        </p>
      )}
    </>
  );
}
