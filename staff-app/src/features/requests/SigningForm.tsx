import { useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenedRequest } from '../../api/requests';
import type { CodeDevice } from '../../api/signingForms';
import { LINK } from '../../shared/link';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { QrCode } from '../../shared/QrCode';
import { useLimitText } from '../../shared/useLimitText';
import { EmailedForm } from './EmailedForm';
import { SIGNING } from './places';
import { Under18Reminder } from './Under18Reminder';
import { useDeviceText } from './useDeviceText';
import { unlessSigned } from './unlessSigned';
import { useSigningForm } from './useSigningForm';

/** Those with a code. */
const DEVICES: readonly CodeDevice[] = ['TABLET', 'PHONE'];

interface SigningFormProps {
  practice: string;
  pack: string;
  email: string;
  /** Of the Patient, such as 1961-04-23. */
  dateOfBirth: string;
  someoneElseSigns: boolean;
  /** A part of the form is signed, so nobody can change it any more. */
  isFrozen: boolean;
  /** Of the Patient. */
  patientEmail: string | undefined;
  /** Where it was emailed to last, as the page was loaded. */
  lastEmail: OpenedRequest['lastEmail'];
  /** It was emailed since, so the page is loaded again. */
  onEmailed: () => void;
  /** Whether somebody has compared the details of the Patient. */
  isPatientChecked: boolean;
  /** Nobody may see whose it is, and so no email address. */
  isShort: boolean;
  onSessionChanged: () => void;
  /** Says whether the focus was in here. */
  onSigned: (hadFocus: boolean) => void;
}

/**
 * Whoever signs does so on the practice's tablet, on their own phone or at home, where nobody is
 * signed in.
 */
export function SigningForm(props: SigningFormProps) {
  const { practice, pack, email, dateOfBirth, someoneElseSigns, isPatientChecked } = props;
  const { isFrozen, patientEmail, lastEmail, onEmailed, isShort, onSessionChanged, onSigned } =
    props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('signing.limit');
  const deviceText = useDeviceText();
  const here = useRef<HTMLElement>(null);
  /** Then the address that somebody typed stays, only hidden. */
  const [wasLong, setWasLong] = useState(!isShort);
  if (!isShort && !wasLong) {
    setWasLong(true);
  }
  const tellSigned = useCallback(() => {
    onSigned(here.current?.contains(document.activeElement) ?? false);
  }, [onSigned]);
  const form = useSigningForm(practice, pack, email, onSessionChanged, tellSigned);
  const { progress, code } = form;
  const device = deviceText(progress?.device);
  // What was pressed comes first.
  const problem = form.problem ?? form.stopped;
  // Never a code, also when the server knows something that this page doesn't know yet.
  const stage = progress && code === undefined ? `signing.stage.${progress.stage}` : '';
  const correction = progress?.correction && `signing.correction.${progress.correction}`;
  const isOpen = progress?.stage === 'OPENED' || progress?.stage === 'READING';
  // Before anybody presses: whatever device the new code is for, it ends the last one.
  const ends = isOpen
    ? t('signing.endsForm', { device })
    : progress?.stage === 'CODE_SHOWN' && t('signing.endsCode');
  return (
    <section ref={here} id={SIGNING} className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('signing.title')}</h2>
      {correction && (
        <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
          <p className="font-semibold">{t('signing.needsCorrecting')}</p>
          <p>
            {i18n.exists(correction)
              ? t(correction as 'signing.correction.NAME')
              : t('signing.correction.SOMETHING_ELSE')}
          </p>
          {isFrozen ? (
            <p>{t('signing.closeInstead')}</p>
          ) : (
            <Link to={`/prepare/${pack}`} className="justify-self-start rounded py-1 underline">
              {t('signing.correct')}
            </Link>
          )}
        </div>
      )}
      <Under18Reminder dateOfBirth={dateOfBirth} someoneElseSigns={someoneElseSigns} />
      <p aria-live="polite">
        {code
          ? t(`signing.scan.${code.device}`)
          : i18n.exists(stage)
            ? t(stage as 'signing.stage.OPENED', { device })
            : undefined}
      </p>
      <p aria-live="polite" className={form.isOld ? 'text-need' : 'sr-only'}>
        {form.isOld && t('signing.old')}
      </p>
      {code && (
        <>
          <QrCode text={code.address} label={t('signing.code', { device })} />
          <p>{t('signing.left', { count: form.minutesLeft })}</p>
        </>
      )}
      <p className="text-soft">{ends || t('signing.help')}</p>
      <p className="text-soft">{t('signing.which')}</p>
      {!isPatientChecked && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('patientCheck.reminder')}</p>
      )}
      <div className="flex flex-wrap gap-3">
        {DEVICES.map((one) => (
          <div key={one}>
            <MainButton
              label={form.busy === one ? t('signing.busy') : t(`signing.show.${one}`)}
              busy={form.busy !== undefined}
              onClick={() => {
                form.show(one);
              }}
            />
          </div>
        ))}
      </div>
      <Problem
        text={
          problem &&
          (problem.result === 'limit'
            ? limitText(problem)
            : t(`signing.refused.${unlessSigned(problem.result, isFrozen)}`))
        }
      />
      {!isFrozen && (problem?.result === 'entry-rejected' || problem?.result === 'entry-twice') && (
        <Link to={`/prepare/${pack}`} className={LINK}>
          {t('signing.correct')}
        </Link>
      )}
      {progress?.canEmail && wasLong && (
        <div className="contents" hidden={isShort}>
          <EmailedForm
            practice={practice}
            pack={pack}
            email={email}
            patientEmail={patientEmail}
            lastEmail={lastEmail}
            onEmailed={onEmailed}
            someoneElseSigns={someoneElseSigns}
            isFrozen={isFrozen}
            isPatientChecked={isPatientChecked}
            progress={progress}
            onChanged={form.askAgain}
            onSessionChanged={onSessionChanged}
          />
        </div>
      )}
    </section>
  );
}
