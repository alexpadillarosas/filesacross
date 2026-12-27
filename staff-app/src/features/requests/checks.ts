import type { MissingForSending, PatientCheck } from '../../api/patientChecks';
import type { SigningPack } from '../../api/requests';
import type { SignedForm, SignerCheck } from '../../api/signedForms';

/** A Request or a SigningPack, as the server gave it. */
interface Checked {
  patientCheck?: PatientCheck;
  missing: MissingForSending[];
  signedForm?: SignedForm;
}

/** With what the server has just said about the check of the Patient. An older one changes nothing. */
export function withPatientCheck<T extends Checked>(shown: T, check: PatientCheck): T {
  if ((shown.patientCheck?.version ?? 0) > check.version) {
    return shown;
  }
  const others = shown.missing.filter((one) => one !== 'PATIENT_CHECK');
  return {
    ...shown,
    patientCheck: check,
    missing: check.state === 'RECORDED' ? others : ['PATIENT_CHECK', ...others],
  };
}

/** The same for the check of whoever signed. Once it is recorded, it can only be corrected. */
export function withSignerCheck<T extends Checked>(shown: T, check: SignerCheck): T {
  const { signedForm } = shown;
  if (!signedForm || (signedForm.check?.version ?? 0) > check.version) {
    return shown;
  }
  return {
    ...shown,
    signedForm: { ...signedForm, check },
    missing: shown.missing.filter((one) => one !== 'SIGNER_CHECK'),
  };
}

/** The versions of the checks only go up. An answer about something else can be older than they are. */
export function withNewestChecks(now: SigningPack, before: SigningPack | undefined): SigningPack {
  const shown = before?.patientCheck ? withPatientCheck(now, before.patientCheck) : now;
  const signer = before?.signedForm?.check;
  return signer ? withSignerCheck(shown, signer) : shown;
}
