import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** How far the form got on the practice's tablet. */
export type FormProgress = Schemas['FormProgress'];

/**
 * What a QR code says, and when it stops working: a moment of performance.now(), because the clock of
 * a computer can be set while the code is shown.
 */
export interface FormCode {
  /** As the progress names it too. */
  form: string;
  address: string;
  endsAt: number;
}

export type CodeResult =
  OpenResult<FormCode> | { result: 'practice-not-checked' | 'pack-signed' | 'pack-ended' };

const REFUSALS = ['practice-not-checked', 'pack-signed', 'pack-ended'] as const;

/** The last code, and the form that it opened, stop. Rejects when the server didn't answer. */
export async function showFormCode(
  practice: string,
  pack: string,
  email: string,
): Promise<CodeResult> {
  const signal = AbortSignal.timeout(20_000);
  const asked = performance.now();
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/form/code',
    { params: { path: { practice, pack } }, body: { typedBy: email }, signal },
  );
  if (data?.address) {
    const { form, address, secondsLeft } = data;
    return { result: 'done', shown: { form, address, endsAt: asked + secondsLeft * 1000 } };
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
