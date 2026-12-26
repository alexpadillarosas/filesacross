import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** When and how it was signed, and by whom. */
export type SignedForm = Schemas['SignedForm'];

/** What Staff saw when they checked who signed for the Patient. */
export type SignerCheck = Schemas['SignerCheck'];
/** Why that wasn't accepted. */
export type WrongSignerCheck = Schemas['WrongSignerCheck'];

const REFUSALS = ['signer-check-changed', 'pack-sent', 'pack-ended'] as const;

export type SignerCheckResult =
  | OpenResult<SignerCheck>
  | { result: 'wrong'; why: WrongSignerCheck }
  /** Nothing was saved. */
  | { result: (typeof REFUSALS)[number] };

/** Changed: what is stored isn't what was signed. */
export type SignedFormResult = OpenResult<Blob> | { result: 'changed' };

/**
 * The file that was signed. Each time is recorded as an opening. Rejects when the server didn't
 * answer.
 */
export async function openSignedForm(
  practice: string,
  pack: string,
  email: string,
): Promise<SignedFormResult> {
  const signal = AbortSignal.timeout(30_000);
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/signed-form/open',
    {
      params: { path: { practice, pack } },
      body: { openedBy: email },
      parseAs: 'blob',
      signal,
    },
  );
  if (data) {
    return { result: 'done', shown: data };
  }
  return error.code === 'signed-form-changed'
    ? { result: 'changed' }
    : refusalOf(error, practice, email, signal);
}

/**
 * Records what was seen, or corrects it. Rejects when the server didn't decide. The same can then be
 * sent again, and is recorded once.
 *
 * @param version of the check that is on the page, or 0 for none
 */
export async function recordSignerCheck(
  practice: string,
  pack: string,
  email: string,
  version: number,
  seen: string,
): Promise<SignerCheckResult> {
  const signal = AbortSignal.timeout(20_000);
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/signing-packs/{pack}/signer-check',
    { params: { path: { practice, pack } }, body: { version, typedBy: email, seen }, signal },
  );
  if (data?.version !== undefined) {
    return { result: 'done', shown: data };
  }
  if (error && 'why' in error) {
    return { result: 'wrong', why: error.why };
  }
  const refusal = REFUSALS.find((one) => one === error?.code);
  return refusal ? { result: refusal } : refusalOf(error, practice, email, signal);
}
