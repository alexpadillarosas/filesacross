import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** A Request without anything about its Patient. */
export type SupportRequest = Schemas['SupportRequest'];
export type SupportOpened = Schemas['SupportOpened'];
export type SupportEmailSent = Schemas['SupportEmailSent'];
export type SupportFile = Schemas['SupportFile'];
export type SupportEntry = Schemas['SupportEntry'];
export type SupportStuck = Schemas['SupportStuck'];
export type SupportOpening = Schemas['SupportOpening'];

/**
 * Everybody but the Super Admin hears that there is no such address, also once the session has ended.
 * So the page must ask who is signed in.
 */
const isOver = (error: { code: string } | undefined) =>
  sessionChanged(error) || error?.code === 'not-found';

/** A Reference as it was typed, or a practice, and then the last Request of the list so far. */
export type SupportQuestion = { reference: string } | { practice: string; after?: SupportRequest };

/** The newest first. Rejects when the server didn't answer. */
export async function searchForSupport(
  question: SupportQuestion,
  signal: AbortSignal,
): Promise<{ requests: SupportRequest[]; more: boolean } | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/support/search', {
    // In the body, so that no Reference is in an address.
    body:
      'reference' in question
        ? question
        : {
            practice: question.practice,
            ...(question.after && {
              before: question.after.id,
              beforeMadeAt: question.after.madeAt,
            }),
          },
    signal,
  });
  if (data?.requests) {
    return data;
  }
  if (isOver(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/**
 * Each call that works is written in the support log. Rejects when the server didn't answer.
 *
 * @returns "not-found" also for whoever isn't the Super Admin any more
 */
export async function openForSupport(
  request: string,
): Promise<SupportOpened | 'not-found' | 'session-changed'> {
  const { data, error } = await api.POST('/api/staff/support/requests/{request}/openings', {
    params: { path: { request } },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.request) {
    return data;
  }
  if (error?.code === 'not-found') {
    return error.code;
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** The oldest first. Rejects when the server didn't answer. */
export async function findSupportProblems(
  signal: AbortSignal,
): Promise<{ problems: SupportStuck[]; more: boolean } | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/support/problems', { signal });
  if (data?.problems) {
    return data;
  }
  if (isOver(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}

/** The newest first, or those before one of them. Rejects when the server didn't answer. */
export async function findSupportOpenings(
  before: string | undefined,
  signal: AbortSignal,
): Promise<{ openings: SupportOpening[]; more: boolean } | 'session-changed'> {
  const { data, error } = await api.GET('/api/staff/support/openings', {
    params: { query: before ? { before } : {} },
    signal,
  });
  if (data?.openings) {
    return data;
  }
  if (isOver(error)) {
    return 'session-changed';
  }
  throw new Error('No useful answer');
}
