import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** How far the form got on the tablet, on the phone or by email. */
export type FormProgress = Schemas['FormProgress'];
export type SigningDevice = Schemas['SigningDevice'];
/** Those that a code is shown for. */
export type CodeDevice = Exclude<SigningDevice, 'EMAIL' | 'PUBLIC_PAGE'>;
/** The last email with a link to the form. */
export type EmailedForm = Schemas['EmailedForm'];

/**
 * What a QR code says, and when it stops working: a moment of performance.now(), because the clock of
 * a computer can be set while the code is shown.
 */
export interface FormCode {
  /** As the progress names it too. */
  form: string;
  device: CodeDevice;
  address: string;
  endsAt: number;
}

export type CodeResult =
  | OpenResult<FormCode>
  | { result: (typeof REFUSALS)[number] }
  /** The server doesn't understand this page any more, because it is from before an update. */
  | { result: 'page-old' };

const REFUSALS = [
  'practice-not-checked',
  'pack-signed',
  'pack-ended',
  'entry-rejected',
  'entry-twice',
] as const;

/**
 * The last code, and the form that it opened, stop, whatever the device was. Rejects when the
 * server didn't answer.
 */
export async function showFormCode(
  practice: string,
  pack: string,
  email: string,
  device: CodeDevice,
): Promise<CodeResult> {
  const signal = AbortSignal.timeout(20_000);
  const asked = performance.now();
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/form/code',
    { params: { path: { practice, pack } }, body: { typedBy: email, device }, signal },
  );
  if (data?.address) {
    const { form, address, secondsLeft } = data;
    return { result: 'done', shown: { form, device, address, endsAt: asked + secondsLeft * 1000 } };
  }
  if (error?.code === 'bad-request') {
    return { result: 'page-old' };
  }
  const reason = REFUSALS.find((one) => one === error?.code);
  return reason ? { result: reason } : refusalOf(error, practice, email, signal);
}

export type EmailFormResult =
  | OpenResult<undefined>
  | {
      result: (typeof REFUSALS)[number] | 'form-email-changed' | 'form-email-refused';
    }
  | { result: 'email-wrong' }
  | { result: 'page-old' };

const EMAIL_REFUSALS = [
  ...REFUSALS,
  'form-email-changed',
  'form-email-refused',
  'email-wrong',
] as const;

/**
 * Emails a link to the form, which ends the one before. Rejects when the server didn't answer.
 *
 * @param address where it goes, which can be another one than that of the Patient
 * @param seen the last email that the page showed, by its form
 */
export async function emailForm(
  practice: string,
  pack: string,
  email: string,
  address: string,
  seen: string | undefined,
): Promise<EmailFormResult> {
  const signal = AbortSignal.timeout(20_000);
  const { error, response } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/form/email',
    {
      params: { path: { practice, pack } },
      body: { typedBy: email, address, ...(seen !== undefined && { seen }) },
      signal,
    },
  );
  if (response.status === 204) {
    return { result: 'done', shown: undefined };
  }
  if (error?.code === 'bad-request') {
    return { result: 'page-old' };
  }
  const reason = EMAIL_REFUSALS.find((one) => one === error?.code);
  return reason ? { result: reason } : refusalOf(error, practice, email, signal);
}

/** Rejects when the server didn't answer. */
export async function formProgress(
  practice: string,
  pack: string,
  email: string,
  signal: AbortSignal,
): Promise<OpenResult<FormProgress>> {
  const { data, error } = await api.GET(
    '/api/staff/practices/{practice}/signing-packs/{pack}/form',
    { params: { path: { practice, pack } }, signal },
  );
  return data?.stage ? { result: 'done', shown: data } : refusalOf(error, practice, email, signal);
}
