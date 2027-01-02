import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];
export type TeamRole = Schemas['TeamRole'];

/** What happened to the last email of an open invitation or reset. */
export type EmailState =
  | 'NOT_SENT'
  | 'TRYING_AGAIN'
  | 'SENT'
  | 'DELIVERED'
  | 'DELAYED'
  | 'NOT_TRIED'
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
  role: Schemas['Role'];
  state: 'JOINED' | 'RESET' | 'RESET_EXPIRED' | 'WAITING' | 'EXPIRED';
  /** Missing for whoever joined, and when nothing is left of the email. */
  emailState?: EmailState;
  /** How often the invitation was sent, or a link after a reset. */
  timesSent: number;
  /** Is a Practice Admin, or was one within the last 7 days: only FilesAcross resets this one. */
  resetNeedsCall: boolean;
}

/** Whether the person must still set up the sign-in again. */
export const isReset = ({ state }: Person) => state === 'RESET' || state === 'RESET_EXPIRED';

/** Not somebody who is only invited. */
export const belongs = (person: Person) => person.state === 'JOINED' || isReset(person);

/** Which practice, and whether its own Practice Admin asks or the Super Admin. */
export interface Place {
  practice: string;
  own: boolean;
}

export interface FoundPeople {
  /** Only for the Super Admin, who sees several practices. */
  practiceName?: string;
  /** The ID of the Practice Admin who asks. */
  you?: string;
  people: Person[];
}

/** Everybody who joined, and every open invitation. Rejects when the server didn't answer. */
export function listPeople({ practice, own }: Place, signal: AbortSignal) {
  return own ? listTeam(practice, signal) : listPeopleOf(practice, signal);
}

/** Its own practice is missing only when somebody else signed in meanwhile. */
const teamChanged = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-found' || sessionChanged(error);

async function listTeam(
  practice: string,
  signal: AbortSignal,
): Promise<FoundPeople | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/practices/{practice}/team', {
    params: { path: { practice } },
    signal,
  });
  if (data?.people) {
    return data;
  }
  if (teamChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

async function listPeopleOf(
  practice: string,
  signal: AbortSignal,
): Promise<FoundPeople | 'not-found' | 'session-changed'> {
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

/** What must be corrected in a new invitation. */
export type WrongField = Schemas['WrongField'];

const REASONS = [
  'email-wrong',
  'email-taken',
  'form-used',
  'invitation-ended',
  'practice-suspended',
  'temporarily-unavailable',
] as const;
export type InvitationProblem = (typeof REASONS)[number];
/** The practice sent too many. Nothing was sent, and the next one can go at this moment. */
export interface InvitationLimit {
  nextAt: string;
}
export type InvitationResult = 'sent' | InvitationProblem | InvitationLimit | 'session-changed';

function resultOf(
  data: { id: string } | undefined,
  error: { code: string; nextAt?: string } | undefined,
): InvitationResult {
  if (data?.id) {
    return 'sent';
  }
  if (error?.code === 'invitation-limit' && error.nextAt) {
    return { nextAt: error.nextAt };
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
  /** Empty until somebody chose it. The Super Admin doesn't choose, and invites Practice Admins. */
  role: TeamRole | '';
}

/** Rejects when the server didn't decide. The invitation may be there all the same. */
export async function invite(
  { practice, own }: Place,
  { role, ...person }: NewInvitation,
): Promise<InvitationResult | { wrong: WrongField[] }> {
  const params = { path: { practice } };
  const signal = AbortSignal.timeout(20_000);
  const { data, error } = own
    ? await api.POST('/api/staff/practices/{practice}/team/invitations', {
        params,
        body: role ? { ...person, role } : person,
        signal,
      })
    : await api.POST('/api/staff/practices/{practice}/invitations', {
        params,
        body: person,
        signal,
      });
  if (error && 'wrong' in error && error.wrong.length > 0) {
    return { wrong: error.wrong };
  }
  return own && teamChanged(error) ? 'session-changed' : resultOf(data, error);
}

/**
 * With a new link, to the same address or to a corrected one. It names what the page shows, so that
 * a lost answer or another window never sends a second email.
 */
export async function sendAgain(
  { practice, own }: Place,
  { id: invitation, timesSent }: Person,
  email: string,
): Promise<InvitationResult> {
  const body = { email, timesSent };
  const signal = AbortSignal.timeout(20_000);
  const { data, error } = own
    ? await api.POST('/api/staff/practices/{practice}/team/invitations/{invitation}/send-again', {
        params: { path: { practice, invitation } },
        body,
        signal,
      })
    : await api.POST('/api/staff/invitations/{invitation}/send-again', {
        params: { path: { invitation } },
        body,
        signal,
      });
  return own && teamChanged(error) ? 'session-changed' : resultOf(data, error);
}

/** Also "cancelled" when it was cancelled before. */
export async function cancelInvitation(
  { practice, own }: Place,
  invitation: string,
): Promise<'cancelled' | 'invitation-ended' | 'practice-suspended' | 'session-changed'> {
  const signal = AbortSignal.timeout(20_000);
  const { error, response } = own
    ? await api.DELETE('/api/staff/practices/{practice}/team/invitations/{invitation}', {
        params: { path: { practice, invitation } },
        signal,
      })
    : await api.DELETE('/api/staff/invitations/{invitation}', {
        params: { path: { invitation } },
        signal,
      });
  if (response.status === 204) {
    return 'cancelled';
  }
  if (error?.code === 'invitation-ended' || error?.code === 'practice-suspended') {
    return error.code;
  }
  if (own ? teamChanged(error) : sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

const TEAM_REASONS = [
  'not-found',
  'last-practice-admin',
  'reset-open',
  'practice-suspended',
] as const;
export type TeamProblem = (typeof TEAM_REASONS)[number];
export type TeamResult = 'done' | TeamProblem | 'session-changed';

function teamResult(response: Response, error: { code: string } | undefined): TeamResult {
  if (response.status === 204) {
    return 'done';
  }
  const reason = TEAM_REASONS.find((one) => one === error?.code);
  if (reason) {
    return reason;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** Also "done" when the person had this role before. Rejects when the server didn't decide. */
export async function changeRole(
  practice: string,
  person: string,
  role: TeamRole,
): Promise<TeamResult> {
  const { error, response } = await api.POST(
    '/api/staff/practices/{practice}/team/people/{person}/role',
    {
      params: { path: { practice, person } },
      body: { role },
      signal: AbortSignal.timeout(20_000),
    },
  );
  return teamResult(response, error);
}

/** Also "done" when the person was removed before. Rejects when the server didn't decide. */
export async function removePerson(practice: string, person: string): Promise<TeamResult> {
  const { error, response } = await api.DELETE(
    '/api/staff/practices/{practice}/team/people/{person}',
    {
      params: { path: { practice, person } },
      signal: AbortSignal.timeout(20_000),
    },
  );
  return teamResult(response, error);
}
