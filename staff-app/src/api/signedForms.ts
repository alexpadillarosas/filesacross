import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenResult } from './requests';

/** When and how the Patient signed. */
export type SignedForm = components['schemas']['SignedForm'];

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
