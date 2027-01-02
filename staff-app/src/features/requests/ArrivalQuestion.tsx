import { useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ROUTES, type Route } from '../../api/requestArrivals';
import type { OpenedRequest } from '../../api/requests';
import { Choice } from '../../shared/Choice';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { PersonTold } from './PersonTold';
import { SentOthers } from './StopSent';

interface ArrivalQuestionProps {
  request: OpenedRequest;
  /** Empty when nothing is chosen. */
  route: Route | '';
  /** Somebody pressed without choosing one. */
  isMissing: boolean;
  problem: string | undefined;
  busy: boolean;
  onRoute: (route: Route | '') => void;
  onRecord: () => void;
  onBack: () => void;
}

const NEED = 'rounded-xl bg-needbg px-4 py-3 text-need';

/** How it arrived, and everything that somebody must know before, because nobody can undo it. */
export function ArrivalQuestion(props: ArrivalQuestionProps) {
  const { request, route, isMissing, problem, busy, onRoute, onRecord, onBack } = props;
  const { t } = useTranslation();
  const title = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => {
    title.current?.focus();
  }, []);
  const { reference, oldPractice } = request;
  const name = isolated(oldPractice.name);
  return (
    <form
      noValidate
      className="grid w-full gap-3"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onRecord();
        }
      }}
    >
      <h2 ref={title} tabIndex={-1} className="text-lg font-bold">
        {t('arrived.title')}
      </h2>
      <p className="font-semibold wrap-anywhere">{t('stop.whichHidden', { name, reference })}</p>
      <Choice
        label={t('arrived.question')}
        value={route}
        options={ROUTES.map((value) => ({ value, label: t(`arrived.route.${value}`) }))}
        none={t('stop.choose')}
        readOnly={busy}
        onChange={onRoute}
        problem={isMissing ? t('arrived.missing') : undefined}
      />
      <p aria-live="polite" className={route === 'USB' ? NEED : 'sr-only'}>
        {route === 'USB' && t(hasStopped(request) ? 'arrived.usbStopped' : 'arrived.usb', { name })}
      </p>
      <Effects request={request} />
      <SentOthers others={request.sentOthers} />
      <Problem takesFocus text={problem} />
      <div className="justify-self-start">
        <MainButton label={t(busy ? 'stop.busy' : 'arrived.record')} busy={busy} />
      </div>
      <TextButton label={t('arrived.back')} busy={busy} onClick={onBack} />
    </form>
  );
}

/** At Ready to send, it was opened again, and the link ended before that. */
const hasStopped = ({ status }: OpenedRequest) =>
  status === 'REFUSED' || status === 'READY_TO_SEND';

/** What stops, what is deleted, and who hears of it. */
function Effects({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { status, arriving, oldPractice, stop } = request;
  const name = isolated(oldPractice.name);
  const isStopped = hasStopped(request);
  const others = stop?.others ?? 0;
  const telling = arriving?.telling;
  const phone = groupPhone(oldPractice.phone);
  return (
    <>
      {status === 'BEING_CHECKED' && (
        <p className={`font-semibold ${NEED}`}>{t('arrived.checked', { name })}</p>
      )}
      <p>
        {isStopped
          ? t('stop.linkStopped', { name })
          : `${t('stop.linkStops', { name })} ${t('arrived.noReminders')}`}
      </p>
      {/* Nobody here learns whether there are any. */}
      {!isStopped && status !== 'BEING_CHECKED' && <p>{t('arrived.unsent', { name })}</p>}
      {telling === 'EMAIL' && <p>{t('arrived.email', { name })}</p>}
      {telling === 'NOBODY' && <Nobody request={request} />}
      {telling && telling !== 'EMAIL' && telling !== 'NOBODY' && (
        <p className="font-semibold">{t(`stop.telling.${telling}`, { name, phone })}</p>
      )}
      <PersonTold told={request.arrival} about="ARRIVED" />
      {others > 0 && <p>{t('stop.others', { count: others })}</p>}
      <p className="font-semibold">{t('arrived.noUndo', { name })}</p>
    </>
  );
}

/** Why the Old Practice hears nothing now. It never got it, it was told before, or somebody had to phone. */
function Nobody({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { status, arriving, oldPractice } = request;
  const names = { name: isolated(oldPractice.name), phone: groupPhone(oldPractice.phone) };
  const earlier = arriving?.earlier;
  if (earlier === 'NOT_TOLD' || earlier === 'UNSURE') {
    return <p className="font-semibold">{t('arrived.hadToPhone', names)}</p>;
  }
  if (status === 'READY_TO_SEND') {
    return <p>{t(earlier ? 'arrived.toldBefore' : 'arrived.neverGot', names)}</p>;
  }
  return <p>{t(earlier ? 'arrived.stillKnown' : 'stop.telling.NOBODY', names)}</p>;
}
