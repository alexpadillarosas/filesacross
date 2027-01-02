import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findRequests, type SigningPack } from '../../api/requests';
import { LINK } from '../../shared/link';
import { Detail } from '../../shared/Detail';
import { longDate } from '../../shared/dates';
import { groupPhone } from '../../shared/phone';
import { openedPage } from '../../shared/openedPage';
import { useNewRequestsStopped } from '../../shared/NoNewRequests';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { usePlaceText } from '../../shared/usePlaceText';
import { AppointmentForm } from './AppointmentForm';
import { withPatientCheck, withSignerCheck } from './checks';
import { canCorrect, isFromPublicPage } from './form';
import { CheckFirst, Missing } from './Missing';
import { PatientCheckPart } from './PatientCheckPart';
import { SignedFormFile } from './SignedFormFile';
import { useStatusText } from './useStatusText';
import { WhoSigned, type Reload } from './WhoSigned';

interface SignedRequestsProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  pack: SigningPack;
  onChanged: (now: SigningPack, isSaved: boolean) => void;
  /** What the server has just said about a part of it. */
  onPart: (change: (before: SigningPack) => SigningPack) => void;
  /** Another one that begins with the same details. */
  onPrepare: () => void;
  onSessionChanged: () => void;
}

/** What was signed, or has ended. Only the appointment of an open one can still change. */
export function SignedRequests(props: SignedRequestsProps) {
  const { practice, email, pack, onChanged, onPart, onPrepare, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const statusText = useStatusText();
  const { previousName, phone, appointment } = pack;
  const isEnded = pack.state === 'ENDED';
  const isFromWebsite = pack.requests.some(({ status }) => status === 'NEW_FROM_WEBSITE');
  const placeText = usePlaceText();
  const isStopped = useNewRequestsStopped();
  /** It ended while somebody changed the appointment, so the form for it is gone. */
  const [tooLate, setTooLate] = useState(false);
  const [reload, setReload] = useState<Reload>();
  /** Only the last question counts, and none after the page is gone. */
  const asking = useRef<AbortController>(undefined);
  useEffect(
    () => () => {
      asking.current?.abort();
    },
    [],
  );
  /** Without an answer, what is there stays. */
  async function showChanges() {
    asking.current?.abort();
    const mine = new AbortController();
    asking.current = mine;
    setReload('loading');
    const opened = { page: openedPage(pack.id), openedBy: email };
    const signal = AbortSignal.any([mine.signal, AbortSignal.timeout(20_000)]);
    const found = await findRequests(practice, pack.id, opened, signal).catch(() => undefined);
    if (mine.signal.aborted) {
      return;
    }
    setReload(found?.result === 'done' ? undefined : 'failed');
    if (found?.result === 'done') {
      onChanged(found.shown, false);
    } else if (found?.result === 'session-changed') {
      onSessionChanged();
    }
  }
  return (
    <>
      <Problem takesFocus text={tooLate ? t('request.pack-ended') : undefined} />
      <p>{t(isEnded ? 'request.endedHelp' : 'request.signedHelp')}</p>
      <dl className="grid gap-2">
        <Detail label={t('request.field.name')}>{pack.name}</Detail>
        <Detail label={t('request.field.dateOfBirth')}>
          {longDate(pack.dateOfBirth, i18n.language)}
        </Detail>
        {previousName && <Detail label={t('request.previousName')}>{previousName}</Detail>}
        {pack.email && <Detail label={t('request.field.email')}>{pack.email}</Detail>}
        {phone && <Detail label={t('request.field.phone')}>{groupPhone(phone)}</Detail>}
        <Detail label={t('request.field.someoneElseSigns')}>
          {t(pack.someoneElseSigns ? 'request.yes' : 'request.no')}
        </Detail>
        {isEnded && appointment && (
          <Detail label={t('request.appointment')}>{longDate(appointment, i18n.language)}</Detail>
        )}
      </dl>
      {!isEnded &&
        // Nothing about it can be checked before somebody has accepted it.
        (isFromWebsite ? <CheckFirst /> : <Missing missing={pack.missing} />)}
      <PatientCheckPart
        practice={practice}
        pack={pack.id}
        packVersion={pack.version}
        name={pack.name}
        dateOfBirth={pack.dateOfBirth}
        isNotBelieved={pack.notBelieved}
        email={email}
        check={pack.patientCheck}
        // Once it has ended, only the page of the Request offers it, because that says what it is for.
        canCheck={!isEnded && pack.canCheckPatient}
        isSigned
        signed={pack.signedForm}
        onChecked={(now) => {
          onPart((before) => withPatientCheck(before, now));
        }}
        onChanged={() => void showChanges()}
        reload={reload}
        onSessionChanged={onSessionChanged}
      />
      {pack.signedForm && (
        <>
          <SignedFormFile
            practice={practice}
            pack={pack.id}
            email={email}
            reference={pack.requests[0]?.reference ?? ''}
            signed={pack.signedForm}
            onSessionChanged={onSessionChanged}
          />
          <WhoSigned
            practice={practice}
            pack={pack.id}
            email={email}
            signed={pack.signedForm}
            isEnded={isEnded}
            onChecked={(now) => {
              onPart((before) => withSignerCheck(before, now));
            }}
            reload={reload}
            onChanged={() => void showChanges()}
            onSessionChanged={onSessionChanged}
          />
        </>
      )}
      <section className="grid gap-3">
        <h2 className="font-bold">{t('request.oldPractices')}</h2>
        <ul className="grid gap-3">
          {pack.requests.map(({ id, reference, status, closedReason, oldPractice, paperForm }) => (
            <li
              key={id}
              className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere"
            >
              <p className="font-semibold">{placeText(oldPractice)}</p>
              {!oldPractice.state && <p className="text-sm">{t('directory.asWritten')}</p>}
              <p className="text-sm">{t('request.reference', { reference })}</p>
              <p className="text-sm">{statusText({ status, closedReason })}</p>
              {paperForm && (
                <p className="text-sm">
                  {t('paper.signed', {
                    date: longDate(paperForm.signedOn, i18n.language),
                    person: paperForm.by ?? t('emailForm.somebody'),
                  })}
                </p>
              )}
              {/* Each one on paper has a form of its own, and the others can still wait for theirs. */}
              {(paperForm ?? status === 'WAITING_FOR_SIGNATURE') && (
                <Link to={`/requests/${id}`} className={LINK}>
                  {t('paper.openRequest', { reference })}
                </Link>
              )}
            </li>
          ))}
        </ul>
      </section>
      {!isEnded && (
        <AppointmentForm
          practice={practice}
          email={email}
          pack={pack}
          onChanged={(now, isSaved) => {
            // This is newer than what is still on its way.
            asking.current?.abort();
            setReload(undefined);
            setTooLate(!isSaved && now.state === 'ENDED');
            onChanged(now, isSaved);
          }}
          onSessionChanged={onSessionChanged}
        />
      )}
      {!isStopped && !isFromPublicPage(pack) && (
        <TextButton
          label={t(canCorrect(pack) ? 'request.correctedTitle' : 'request.prepareSame')}
          onClick={onPrepare}
        />
      )}
    </>
  );
}
