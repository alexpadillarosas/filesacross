import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { recordArrival, type ArrivalResult, type Route } from '../../api/requestArrivals';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { isFocusLost } from '../../shared/focus';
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
  const [refusal, setRefusal] = useState<Refusal>();
  /** The button is there again, and gets the focus back. */
  const [isBack, setBack] = useState(false);
  /** Recorded here, and the page may not know it yet. */
  const [isDone, setDone] = useState(false);
  const place = useRef<HTMLDivElement>(null);
  const { arriving, otherArrival } = request;
  const hasArrived = otherArrival !== undefined;
  const [hadArrived, setHadArrived] = useState(hasArrived);
  if (hasArrived !== hadArrived) {
    setHadArrived(hasArrived);
    if (hasArrived) {
      // Recorded by somebody, or here with an answer that was lost. There is nothing left to ask.
      setDone(isDone || asked !== undefined);
      setAsked(undefined);
      setRefusal((before) => (before === 'failed' ? undefined : before));
    } else {
      // More files were asked for, so what was said here is about the time before.
      setDone(false);
      setRefusal(undefined);
    }
    setRoute('');
  }
  useLayoutEffect(() => {
    // What was pressed is gone. Whoever is somewhere else meanwhile stays there.
    if (isDone && isFocusLost()) {
      place.current?.focus();
    }
  }, [isDone]);

  async function record(about: OpenedRequest) {
    setRefusal(undefined);
    if (route === '') {
      setMissing(true);
      return;
    }
    setBusy(true);
    const answer = await recordArrival(practice, about, email, route).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      setDone(true);
      setAsked(undefined);
      onChanged();
    } else if (answer === 'session-changed') {
      setRefusal('failed');
      onSessionChanged();
    } else {
      setRefusal(answer);
      if (!CAN_REPEAT.includes(answer)) {
        // What the question said may not be true any more. The route that was chosen stays.
        setAsked(undefined);
        onChanged();
      }
    }
  }

  const isSaid = isDone || hasArrived;
  if (!isSaid && !asked && !arriving && !refusal) {
    return null;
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
          problem={refusal && t(`arrived.refused.${refusal}`)}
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
            setRefusal(undefined);
          }}
        />
      ) : (
        <>
          <Problem takesFocus text={refusal && t(`arrived.refused.${refusal}`)} />
          {(isDone || refusal) && reload === 'failed' && (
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
                    setRefusal(undefined);
                  }}
                />
              </>
            ) : (
              <p>{t('arrived.held', { day: longDate(arriving.heldUntil, i18n.language) })}</p>
            ))}
        </>
      )}
    </section>
  );
}

function HowItArrived({ of }: { of: NonNullable<OpenedRequest['otherArrival']> }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const how = `arrived.how.${of.route ?? ''}`;
  const moment = momentText(of.at);
  return (
    <>
      <p>{t(i18n.exists(how) ? (how as 'arrived.how.USB') : 'arrived.how.OTHER')}</p>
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
  const { told, filesDeleted, oldPractice } = request;
  const mustPhone = told === 'NOT_TOLD' || told === 'UNSURE';
  return (
    <>
      {filesDeleted && <p>{t('stop.filesDeleted')}</p>}
      {told && (
        <p className={mustPhone ? 'font-semibold' : undefined}>
          {t(`arrived.told.${told}`, {
            name: isolated(oldPractice.name),
            phone: groupPhone(oldPractice.phone),
          })}
        </p>
      )}
    </>
  );
}
