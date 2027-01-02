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
  /** The same for one where more files can be asked for. */
  moreFiles?: OpenedRequest['moreFiles'];
}

/** The first of the two is missing from now on, or not any more. The other reasons stay. */
function missingNow(
  shown: Checked,
  what: 'PATIENT_CHECK' | 'SIGNER_CHECK',
  isMissing: boolean,
): Pick<Checked, 'missing' | 'sending' | 'moreFiles'> {
  const change = <Why extends string>(all: Why[]) => [
    ...(isMissing ? [what as unknown as Why] : []),
    ...all.filter((one) => one !== (what as string)),
  ];
  const { missing, sending, moreFiles } = shown;
  return {
    missing: change(missing),
    ...(sending && { sending: { ...sending, missing: change(sending.missing) } }),
    ...(moreFiles && { moreFiles: { ...moreFiles, missing: change(moreFiles.missing) } }),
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

/** All files were confirmed. Nothing of them stays on the page while it is loaded again. */
export function withoutFiles(shown: OpenedRequest): OpenedRequest {
  const now: OpenedRequest = { ...shown, status: 'COMPLETE', rounds: [], ended: [] };
  delete now.received;
  delete now.moreFiles;
  delete now.stop;
  return now;
}

/** Nobody gets these any more. The page says it at once, before it is loaded again. */
export const withoutBlocked = (
  shown: OpenedRequest,
  blocked: readonly string[],
): OpenedRequest => ({
  ...shown,
  rounds: shown.rounds
    .map((round) => ({ ...round, files: round.files.filter(({ id }) => !blocked.includes(id)) }))
    .filter(({ files }) => files.length > 0),
});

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
