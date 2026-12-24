import { api } from './client';
import { sessionChanged } from './sessionChanged';

/** What happened to the last email of an open invitation. */
export type EmailState =
  | 'NOT_SENT'
  | 'TRYING_AGAIN'
  | 'SENT'
  | 'DELIVERED'
  | 'DELAYED'
  | 'RETURNED'
  | 'NO_MAILBOX'
  | 'COMPLAINT'
  | 'FAILED';

export interface Person {
  /** The same before and after joining. */
  id: string;
  /** Missing for somebody who never gave one. */
  name?: string;
  email: string;
  role: 'SUPER_ADMIN' | 'PRACTICE_ADMIN' | 'STAFF';
  state: 'JOINED' | 'WAITING' | 'EXPIRED';
  /** Missing for whoever joined, and when nothing is left of the email. */
  emailState?: EmailState;
  /** How often the invitation was sent. */
  timesSent: number;
}

export interface PeopleOfPractice {
  practiceName: string;
  people: Person[];
}

/** Everybody who joined, and every open invitation. Rejects when the server didn't answer. */
export async function listPeople(
  practice: string,
  signal: AbortSignal,
): Promise<PeopleOfPractice | 'not-found' | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/people', {
    params: { path: { practice } },
    signal,
  });
  if (data?.people) {
    return data;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'not-found') {
    return 'not-found';
  }
  throw new Error('No useful answer');
}

const REASONS = [
  'name-missing',
  'name-too-long',
  'email-wrong',
  'email-taken',
  'form-used',
  'invitation-ended',
] as const;
export type InvitationProblem = (typeof REASONS)[number];
export type InvitationResult = 'sent' | InvitationProblem | 'session-changed';

function resultOf(
  data: { id: string } | undefined,
  error: { code: string } | undefined,
): InvitationResult {
  if (data?.id) {
    return 'sent';
  }
  const reason = REASONS.find((one) => one === error?.code);
  if (reason) {
    return reason;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

export interface NewInvitation {
  /** The same each time that this form is sent, so that a lost answer invites nobody twice. */
  form: string;
  name: string;
  email: string;
}

/** Rejects when the server didn't decide. The invitation may be there all the same. */
export async function invite(
  practice: string,
  invitation: NewInvitation,
): Promise<InvitationResult> {
  const { data, error } = await api.POST('/api/staff/practices/{practice}/invitations', {
    params: { path: { practice } },
    body: invitation,
    signal: AbortSignal.timeout(20_000),
  });
  return resultOf(data, error);
}

/**
 * With a new link, to the same address or to a corrected one. It names what the page shows, so that
 * a lost answer or another window never sends a second email.
 */
export async function sendAgain(
  { id: invitation, timesSent }: Person,
  email: string,
): Promise<InvitationResult> {
  const { data, error } = await api.POST('/api/staff/invitations/{invitation}/send-again', {
    params: { path: { invitation } },
    body: { email, timesSent },
    signal: AbortSignal.timeout(20_000),
  });
  return resultOf(data, error);
}

/** Also "cancelled" when it was cancelled before. */
export async function cancelInvitation(
  invitation: string,
): Promise<'cancelled' | 'invitation-ended' | 'session-changed'> {
  const { error, response } = await api.DELETE('/api/staff/invitations/{invitation}', {
    params: { path: { invitation } },
    signal: AbortSignal.timeout(20_000),
  });
  if (response.status === 204) {
    return 'cancelled';
  }
  if (error?.code === 'invitation-ended') {
    return error.code;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
