import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** How far the form got on the tablet or the phone. */
export type FormProgress = Schemas['FormProgress'];
export type SigningDevice = Schemas['SigningDevice'];

/**
 * What a QR code says, and when it stops working: a moment of performance.now(), because the clock of
 * a computer can be set while the code is shown.
 */
export interface FormCode {
  /** As the progress names it too. */
  form: string;
  device: SigningDevice;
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
  device: SigningDevice,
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
