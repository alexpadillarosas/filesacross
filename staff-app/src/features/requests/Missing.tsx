import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { isInDirectory } from '../../api/directory';
import type { MissingForSending } from '../../api/patientChecks';
import type { OpenedRequest } from '../../api/requests';
import type { NotSent } from '../../api/sendings';
import { LINK } from '../../shared/link';
import { useNewRequestsStopped } from '../../shared/NoNewRequests';
import { TextButton } from '../../shared/TextButton';
import type { DirectoryStart } from '../../shared/directoryStart';
import { PATIENT_CHECK, SIGNER_CHECK } from './places';
import { WithoutNames } from './withoutNames';

/** What keeps a signature from being used, for all of its Requests. */
export function Missing({ missing }: { missing: MissingForSending[] }) {
  const { t } = useTranslation();
  return (
    <Reasons
      start={t('missing.start')}
      reasons={missing}
      textOf={(one) => t(`missing.why.${one}`)}
    />
  );
}

/** What somebody signed on the public page waits until the practice has looked at it. */
export function CheckFirst() {
  const { t } = useTranslation();
  return <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('requests.fromWebsite')}</p>;
}

/** Why one Request can't be sent, or wasn't. A few reasons name the Old Practice. */
export function useReasonText({ oldPractice, staying, twice }: OpenedRequest) {
  const { t } = useTranslation();
  return (one: NotSent) =>
    one === 'TWICE_IN_FORM' && twice === 'COMPLETE'
      ? t('missing.completed', { staying: staying?.name })
      : t(`missing.why.${one}`, { old: oldPractice.name, staying: staying?.name });
}

interface MissingForOneProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  reasons: NotSent[];
}

/** What keeps one Request from being sent, and where somebody can do something about it. */
export function MissingForOne({ practice, email, request, reasons }: MissingForOneProps) {
  const { t } = useTranslation();
  const textOf = useReasonText(request);
  // It would prepare a new one.
  const isStopped = useNewRequestsStopped();
  const has = (...some: NotSent[]) => reasons.some((one) => some.includes(one));
  // Both checks are about the Patient, so they are hidden with the names.
  const showFirst = useContext(WithoutNames);
  const goTo = (place: string) => () => {
    if (showFirst) {
      showFirst(place);
    } else {
      document.getElementById(place)?.focus();
    }
  };
  const wasSent = request.status !== 'READY_TO_SEND';
  const entry = request.oldPractice;
  const start: DirectoryStart | undefined = isInDirectory(entry)
    ? { entry, practice, email }
    : undefined;
  return (
    <>
      <Reasons start={t('missing.startOne')} reasons={reasons} textOf={textOf} />
      {has('PATIENT_CHECK') && (
        <TextButton label={t('missing.toPatientCheck')} onClick={goTo(PATIENT_CHECK)} />
      )}
      {has('SIGNER_CHECK') && (
        <TextButton label={t('missing.toSignerCheck')} onClick={goTo(SIGNER_CHECK)} />
      )}
      {has('SIGNATURE_TOO_OLD', 'NEW_SIGNATURE', 'REJECTED') && !isStopped && (
        // One that was sent before isn't corrected. It needs a new form.
        <Link to={`/prepare/${request.pack}/${wasSent ? 'another' : 'corrected'}`} className={LINK}>
          {t(wasSent ? 'answer.new' : 'missing.toCorrected')}
        </Link>
      )}
      {has('REJECTED') && <p>{t('missing.askSupport')}</p>}
      {has('TWICE_IN_FORM') && request.twice !== 'COMPLETE' && (
        <Link to={`/prepare/${request.pack}`} className={LINK}>
          {t('missing.toBoth')}
        </Link>
      )}
      {start && has('ADDRESS', 'SECOND_PERSON', 'ADDRESS_STOPPED', 'CHANGE_PROPOSED') && (
        <Link to="/old-practices" state={start} className={LINK}>
          {t('missing.toOldPractice')}
        </Link>
      )}
    </>
  );
}

interface ReasonsProps {
  start: string;
  reasons: NotSent[];
  textOf: (one: NotSent) => string;
}

function Reasons({ start, reasons, textOf }: ReasonsProps) {
  const { i18n } = useTranslation();
  // Never a code, also when only a later server knows one.
  const known = reasons.filter((one) => i18n.exists(`missing.why.${one}`));
  if (reasons.length === 0) {
    return null;
  }
  return (
    <div className="grid w-full gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
      <p className="font-semibold">{start}</p>
      <ul className="list-disc pl-5">
        {known.map((one) => (
          <li key={one}>{textOf(one)}</li>
        ))}
      </ul>
    </div>
  );
}
