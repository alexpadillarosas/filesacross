import type { PaperForm } from '../../api/paperForms';
import type { MissingForSending, PatientCheck } from '../../api/patientChecks';
import type { OpenedRequest, SigningPack } from '../../api/requests';
import type { RequestSending } from '../../api/sendings';
import type { SignedForm, SignerCheck } from '../../api/signedForms';

/** A Request or a SigningPack, as the server gave it. */
interface Checked {
  patientCheck?: PatientCheck;
  missing: MissingForSending[];
  signedForm?: SignedForm;
  /** Of a Request that somebody signed on paper. Then there is no other form. */
  paperForm?: PaperForm;
  /** Of a Request that is ready to be sent, with every other reason too. */
  sending?: RequestSending;
}

/** The first of the two is missing from now on, or not any more. The other reasons stay. */
function missingNow(
  shown: Checked,
  what: 'PATIENT_CHECK' | 'SIGNER_CHECK',
  isMissing: boolean,
): Pick<Checked, 'missing' | 'sending'> {
  const change = <Why extends string>(all: Why[]) => [
    ...(isMissing ? [what as unknown as Why] : []),
    ...all.filter((one) => one !== (what as string)),
  ];
  const { missing, sending } = shown;
  return {
    missing: change(missing),
    ...(sending && { sending: { ...sending, missing: change(sending.missing) } }),
  };
}

/** With what the server has just said about the check of the Patient. An older one changes nothing. */
export function withPatientCheck<T extends Checked>(shown: T, check: PatientCheck): T {
  if ((shown.patientCheck?.version ?? 0) > check.version) {
    return shown;
  }
  return {
    ...shown,
    patientCheck: check,
    ...missingNow(shown, 'PATIENT_CHECK', check.state !== 'RECORDED'),
  };
}

/** The same for the check of whoever signed. Once it is recorded, it can only be corrected. */
export function withSignerCheck<T extends Checked>(shown: T, check: SignerCheck): T {
  const { signedForm, paperForm } = shown;
  if (paperForm) {
    return (paperForm.check?.version ?? 0) > check.version
      ? shown
      : {
          ...shown,
          paperForm: { ...paperForm, check },
          ...missingNow(shown, 'SIGNER_CHECK', false),
        };
  }
  if (!signedForm || (signedForm.check?.version ?? 0) > check.version) {
    return shown;
  }
  return {
    ...shown,
    signedForm: { ...signedForm, check },
    ...missingNow(shown, 'SIGNER_CHECK', false),
  };
}

/** The versions of the checks only go up. An answer about something else can be older than they are. */
export function withNewestChecks(now: SigningPack, before: SigningPack | undefined): SigningPack {
  const shown = before?.patientCheck ? withPatientCheck(now, before.patientCheck) : now;
  const signer = before?.signedForm?.check;
  return signer ? withSignerCheck(shown, signer) : shown;
}

/** With the moment that the server has just said for one file. The first one stays for good. */
export const withDownload = (
  shown: OpenedRequest,
  file: string,
  firstDownloadedAt: string,
): OpenedRequest => ({
  ...shown,
  rounds: shown.rounds.map((round) => ({
    ...round,
    files: round.files.map((one) => (one.id === file ? { ...one, firstDownloadedAt } : one)),
  })),
});
