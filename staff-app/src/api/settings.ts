import { api } from './client';
import type { components } from './generated/staff';
import { sessionChanged } from './sessionChanged';

type Schemas = components['schemas'];

/** A setting as it counts now, with everything that the page says about it. */
export type SettingNow = Schemas['SettingNow'];
export type SettingName = SettingNow['setting'];
export type SettingChange = Schemas['SettingChange'];

/** What somebody wants: a number, or the standard value. */
export type Wanted = { value: number } | { standard: true };

export type SaveResult =
  | { result: 'saved'; now: SettingNow; everywhere: boolean }
  | { result: 'out-of-range'; lowest: number; highest: number }
  | {
      result: 'contradicts';
      other: SettingName;
      otherValue: number;
      lowest: number;
      highest: number;
    }
  | { result: 'limit'; nextAt: string }
  /** Somebody else was first. */
  | { result: 'changed' }
  | { result: 'practice-suspended' }
  | { result: 'session-changed' };

/** Only when somebody else signed in meanwhile, or this person has another role now. */
const isOfAnother = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-found' || sessionChanged(error);

function refusedOr(error: { code: string } | undefined): 'session-changed' | 'practice-suspended' {
  if (isOfAnother(error)) {
    return 'session-changed';
  }
  if (error?.code === 'practice-suspended') {
    return error.code;
  }
  throw new Error('No useful answer');
}

/**
 * Rejects when the server didn't answer, as everything below.
 *
 * @param practice whose settings they are, or undefined for those of FilesAcross
 */
export async function findSettings(
  practice: string | undefined,
  signal: AbortSignal,
): Promise<SettingNow[] | 'session-changed' | 'practice-suspended'> {
  const { data, error } =
    practice === undefined
      ? await api.GET('/api/staff/settings', { signal })
      : await api.GET('/api/staff/practices/{practice}/settings', {
          params: { path: { practice } },
          signal,
        });
  return data?.settings ?? refusedOr(error);
}

export interface SettingChanges {
  /** The newest first. */
  changes: SettingChange[];
  /** Whether there are older ones, which the server keeps. */
  more: boolean;
}

export async function findSettingChanges(
  practice: string | undefined,
  setting: SettingName,
  signal: AbortSignal,
): Promise<SettingChanges | 'session-changed' | 'practice-suspended'> {
  const { data, error } =
    practice === undefined
      ? await api.POST('/api/staff/settings/history', { body: { setting }, signal })
      : await api.POST('/api/staff/practices/{practice}/settings/history', {
          params: { path: { practice } },
          body: { setting },
          signal,
        });
  return data?.changes ? data : refusedOr(error);
}

/**
 * How many open Requests a new value would count for now. Nothing when nobody could count them, or
 * when the server didn't answer: nobody needs this number to change a setting.
 */
export async function countOpenRequests(
  practice: string | undefined,
  setting: SettingName,
  signal: AbortSignal,
): Promise<number | undefined> {
  try {
    const { data } =
      practice === undefined
        ? await api.POST('/api/staff/settings/open-work', { body: { setting }, signal })
        : await api.POST('/api/staff/practices/{practice}/settings/open-work', {
            params: { path: { practice } },
            body: { setting },
            signal,
          });
    return data?.count ?? undefined;
  } catch {
    return undefined;
  }
}

/**
 * It may be saved all the same when this rejects. The same can be sent again without harm.
 *
 * @param seen what the page showed, so that nothing newer is overwritten
 * @param openWork whether it counts for open Requests, too
 * @param pressedBy the email address of whoever pressed
 */
export async function saveSetting(
  practice: string | undefined,
  seen: SettingNow,
  wanted: Wanted,
  openWork: boolean,
  pressedBy: string,
): Promise<SaveResult> {
  const body = {
    setting: seen.setting,
    ...wanted,
    seenValue: seen.value,
    seenSource: seen.source,
    ...('standard' in wanted && { seenStandard: seen.standard }),
    openWork,
    pressedBy,
  };
  const signal = AbortSignal.timeout(30_000);
  const { data, error } =
    practice === undefined
      ? await api.POST('/api/staff/settings', { body, signal })
      : await api.POST('/api/staff/practices/{practice}/settings', {
          params: { path: { practice } },
          body,
          signal,
        });
  if (data?.now) {
    return { result: 'saved', now: data.now, everywhere: data.everywhere };
  }
  if (error && 'other' in error) {
    const { other, otherValue, lowest, highest } = error;
    return { result: 'contradicts', other, otherValue, lowest, highest };
  }
  if (error && 'lowest' in error) {
    return { result: 'out-of-range', lowest: error.lowest, highest: error.highest };
  }
  if (error && 'nextAt' in error && typeof error.nextAt === 'string') {
    return { result: 'limit', nextAt: error.nextAt };
  }
  if (error?.code === 'setting-changed') {
    return { result: 'changed' };
  }
  return { result: refusedOr(error) };
}
