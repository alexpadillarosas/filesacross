import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { MissingForSending } from '../../api/patientChecks';
import type { OpenedRequest } from '../../api/requests';
import type { NotSent } from '../../api/sendings';
import { LINK } from '../../shared/link';
import { useNewRequestsStopped } from '../../shared/NoNewRequests';
import { TextButton } from '../../shared/TextButton';
import type { DirectoryStart } from '../../shared/directoryStart';
import { PATIENT_CHECK, SIGNER_CHECK } from './places';

/** What keeps a signature from being used, for all of its Requests. */
export function Missing({ missing }: { missing: MissingForSending[] }) {
  const { t } = useTranslation();
  return <Reasons start={t('missing.start')} reasons={missing} />;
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
  // It would prepare a new one.
  const isStopped = useNewRequestsStopped();
  const has = (...some: NotSent[]) => reasons.some((one) => some.includes(one));
  const isRefused = request.status === 'REFUSED';
  const start: DirectoryStart = { entry: request.oldPractice, practice, email };
  return (
    <>
      <Reasons start={t('missing.startOne')} reasons={reasons} />
      {has('PATIENT_CHECK') && (
        <TextButton label={t('missing.toPatientCheck')} onClick={goTo(PATIENT_CHECK)} />
      )}
      {has('SIGNER_CHECK') && (
        <TextButton label={t('missing.toSignerCheck')} onClick={goTo(SIGNER_CHECK)} />
      )}
      {has('SIGNATURE_TOO_OLD', 'NEW_SIGNATURE') && !isStopped && (
        // One that was sent before isn't corrected. It needs a new form.
        <Link
          to={`/prepare/${request.pack}/${isRefused ? 'another' : 'corrected'}`}
          className={LINK}
        >
          {t(isRefused ? 'answer.new' : 'missing.toCorrected')}
        </Link>
      )}
      {has('ADDRESS', 'SECOND_PERSON', 'ADDRESS_STOPPED', 'CHANGE_PROPOSED') && (
        <Link to="/old-practices" state={start} className={LINK}>
          {t('missing.toOldPractice')}
        </Link>
      )}
    </>
  );
}

const goTo = (place: string) => () => {
  document.getElementById(place)?.focus();
};

function Reasons({ start, reasons }: { start: string; reasons: NotSent[] }) {
  const { t, i18n } = useTranslation();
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
          <li key={one}>{t(`missing.why.${one}`)}</li>
        ))}
      </ul>
    </div>
  );
}
