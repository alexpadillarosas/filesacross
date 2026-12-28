import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** The words of one kind of email as they count now, with everything that the page says of it. */
export type EmailWording = Schemas['EmailWording'];
export type EarlierEmailWording = Schemas['EarlierEmailWording'];
export type WrongEmailWords = Schemas['WrongEmailWords'];
export type EmailTemplate = EmailWording['template'];

export interface EmailText {
  subject: string;
  body: string;
}

type Refused = { result: 'wrong'; wrong: WrongEmailWords[] } | { result: 'session-changed' };
export type PreviewResult = ({ result: 'preview' } & EmailText) | Refused;
export type SaveWordsResult =
  | { result: 'saved'; now: EmailWording }
  /** Somebody else was first. */
  | { result: 'changed' }
  | Refused;

function refusedOr(error: object | undefined): Refused {
  if (error && 'wrong' in error) {
    return { result: 'wrong', wrong: error.wrong as WrongEmailWords[] };
  }
  // The second only when somebody else signed in meanwhile.
  const known = error as { code: string } | undefined;
  if (sessionChanged(known) || known?.code === 'not-found') {
    return { result: 'session-changed' };
  }
  throw new Error('No useful answer');
}

/** Rejects when the server didn't answer, as everything below. */
export async function findEmailWords(
  signal: AbortSignal,
): Promise<EmailWording[] | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/email-wordings', { signal });
  if (data?.emails) {
    return data.emails;
  }
  refusedOr(error);
  return 'session-changed';
}

export interface EarlierEmailWordings {
  /** The newest first. */
  versions: EarlierEmailWording[];
  /** Whether there are older ones, which the server keeps. */
  more: boolean;
}

export async function findEarlierEmailWords(
  template: EmailTemplate,
  signal: AbortSignal,
): Promise<EarlierEmailWordings | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/email-wordings/history', {
    body: { template },
    signal,
  });
  if (data?.versions) {
    return data;
  }
  refusedOr(error);
  return 'session-changed';
}

/** It saves nothing. */
export async function previewEmail(
  template: EmailTemplate,
  text: EmailText,
): Promise<PreviewResult> {
  const { data, error } = await api.POST('/api/staff/email-wordings/preview', {
    body: { template, ...text },
    signal: AbortSignal.timeout(30_000),
  });
  return data?.body === undefined ? refusedOr(error) : { result: 'preview', ...data };
}

/**
 * It may be saved all the same when this rejects. The same can be sent again without harm.
 *
 * @param seen what the page showed, so that nothing newer is overwritten
 * @param pressedBy the email address of whoever pressed
 */
export async function saveEmailWords(
  seen: EmailWording,
  { subject, body }: EmailText,
  pressedBy: string,
): Promise<SaveWordsResult> {
  const isStandard = subject === seen.standardSubject && body === seen.standardBody;
  const { data, error } = await api.POST('/api/staff/email-wordings', {
    body: {
      template: seen.template,
      ...(isStandard ? { standard: true } : { subject, body }),
      seenVersion: seen.version,
      pressedBy,
    },
    signal: AbortSignal.timeout(30_000),
  });
  if (data?.template) {
    return { result: 'saved', now: data };
  }
  if ((error as { code: string } | undefined)?.code === 'email-words-changed') {
    return { result: 'changed' };
  }
  return refusedOr(error);
}
