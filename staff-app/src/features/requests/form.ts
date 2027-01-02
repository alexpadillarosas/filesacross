import { isInDirectory, type OldPractice } from '../../api/directory';
import type { ExistingRequest, SigningPack, WrongRequest } from '../../api/requests';
import { dayOf, writtenDate } from '../../shared/dates';
import { groupPhone, phoneDigits } from '../../shared/phone';

/** The fields as they are on the screen. Empty when nothing is filled in. */
export interface RequestForm {
  name: string;
  dateOfBirth: string;
  previousName: string;
  email: string;
  phone: string;
  someoneElseSigns: boolean;
  appointment: string;
  oldPractices: OldPractice[];
}

/** Without the Old Practices, of which two people can add different ones. */
export const FIELDS = [
  'name',
  'dateOfBirth',
  'previousName',
  'email',
  'phone',
  'someoneElseSigns',
  'appointment',
] as const;
export type RequestField = (typeof FIELDS)[number];

/** Everything that must still be there after a look for another Old Practice. */
export interface Draft {
  /** Made once, so that what is sent again after a lost answer prepares nothing twice. */
  form: string;
  typed: RequestForm;
  wrong: WrongRequest[];
  /** How many Old Practices one form may name, once the server has said it. */
  most: number;
  /** Requests that kept this one from being saved, which the person has seen. */
  exists: Existing | undefined;
}

export interface Existing {
  /** They are for the same Patient, or this form prepared them before. */
  why: 'request-exists' | 'form-used';
  requests: ExistingRequest[];
}

export const draftOf = (typed: RequestForm): Draft => ({
  form: crypto.randomUUID(),
  typed,
  wrong: [],
  most: 0,
  exists: undefined,
});

export const emptyForm = (oldPractices: OldPractice[]): RequestForm => ({
  name: '',
  dateOfBirth: '',
  previousName: '',
  email: '',
  phone: '',
  someoneElseSigns: false,
  appointment: '',
  oldPractices,
});

export const formOf = (pack: SigningPack): RequestForm => ({
  name: pack.name,
  dateOfBirth: writtenDate(pack.dateOfBirth),
  previousName: pack.previousName ?? '',
  email: pack.email ?? '',
  phone: groupPhone(pack.phone ?? ''),
  someoneElseSigns: pack.someoneElseSigns,
  appointment: writtenDate(pack.appointment ?? ''),
  oldPractices: pack.requests
    .filter(({ status }) => status !== 'CLOSED' && status !== 'COMPLETE')
    .map(({ oldPractice }) => oldPractice)
    // Only entries of the Directory can be on a form of the Staff.
    .filter(isInDirectory),
});

/**
 * Whether somebody filled it in on the public page. Another one can't begin with it, because an Old
 * Practice that they wrote themselves would be missing there.
 */
export const isFromPublicPage = ({ signedForm }: Pick<SigningPack, 'signedForm'>) =>
  signedForm?.device === 'PUBLIC_PAGE';

/** Those of a signed one that a corrected form takes the place of, because they weren't sent. */
export const toCorrect = (pack: SigningPack) =>
  isFromPublicPage(pack) ? [] : pack.requests.filter(({ status }) => status === 'READY_TO_SEND');

const isThere = (all: OldPractice[], id: string | undefined) => all.some((one) => one.id === id);

/** For one that was merged: another one on the form that is the same Old Practice, if there is one. */
export const otherName = ({ id, sameAs }: OldPractice, all: OldPractice[]) =>
  sameAs && all.find((one) => one.id !== id && (one.id === sameAs || one.sameAs === sameAs));

/** The entry that stays in the place of one that was merged with it, once. */
export const withStaying = (all: OldPractice[], merged: OldPractice, staying: OldPractice) =>
  isThere(all, staying.id)
    ? all.filter(({ id }) => id !== merged.id)
    : all.map((one) => (one.id === merged.id ? staying : one));

/** Whether there are any. */
export const canCorrect = (pack: SigningPack): boolean => toCorrect(pack).length > 0;

/**
 * For another one instead of what was signed or has ended. A corrected form is only for what it
 * corrects. When everything has ended, also with the Old Practices whose Requests were closed.
 * Never with one that refused, so that nobody asks it again by mistake, or with one that FilesAcross
 * didn't accept. One that is there under two names comes once.
 */
export const formAgain = (pack: SigningPack): RequestForm => ({
  ...formOf(pack),
  oldPractices: (canCorrect(pack)
    ? toCorrect(pack)
    : pack.requests.filter(
        ({ status }) => status !== 'REFUSED' && (pack.state === 'ENDED' || status !== 'CLOSED'),
      )
  )
    .map(({ oldPractice }) => oldPractice)
    .filter(isInDirectory)
    // One can have been closed, and then chosen again.
    .filter(({ id }, place, all) => all.findIndex((one) => one.id === id) === place)
    .filter(
      (one, place, all) =>
        !one.rejected && !isThere(all, one.sameAs) && !otherName(one, all.slice(0, place)),
    ),
});

/** For another Old Practice, which nobody has chosen yet, or once more for the same one. */
export const formForAnother = (pack: SigningPack, chosen: OldPractice[]): RequestForm => ({
  ...formOf(pack),
  oldPractices: chosen.filter(({ rejected }) => !rejected),
});

/** What the server would make of it: a number, date or name can be written in several ways. */
function meaning(form: RequestForm, field: RequestField): string {
  const text = String(form[field]);
  switch (field) {
    case 'phone':
      return phoneDigits(text);
    case 'dateOfBirth':
    case 'appointment':
      return dayOf(text);
    case 'email':
      return text.trim().toLowerCase();
    default:
      return text
        .normalize('NFC')
        .replace(/[\s\p{Z}]+/gu, ' ')
        .replace(/\p{C}/gu, '')
        .trim();
  }
}

const differ = (one: RequestForm, other: RequestForm, field: RequestField) =>
  meaning(one, field) !== meaning(other, field);

const without = (some: OldPractice[], others: OldPractice[]) =>
  some.filter(({ id }) => !others.some((other) => other.id === id));

/**
 * What to show after the server has other details than the form began with. What this person changed
 * stays, and everything else is as on the server. Old Practices that either of them added are there,
 * and those that either of them removed are not.
 */
export function merge(typed: RequestForm, before: RequestForm, now: RequestForm): RequestForm {
  const changed = FIELDS.filter((field) => differ(typed, before, field));
  const added = without(typed.oldPractices, before.oldPractices);
  const removed = without(before.oldPractices, typed.oldPractices);
  return {
    ...now,
    ...Object.fromEntries(changed.map((field) => [field, typed[field]])),
    oldPractices: [...without(now.oldPractices, removed), ...without(added, now.oldPractices)],
  };
}

/** Where this person and somebody else changed the same field to something else. */
export const conflicts = (typed: RequestForm, before: RequestForm, now: RequestForm) =>
  FIELDS.filter(
    (field) =>
      differ(typed, before, field) && differ(now, before, field) && differ(typed, now, field),
  );

/** Whether a warning about the same Patient can be another one now. */
export const isAboutOthers = (one: RequestForm, other: RequestForm): boolean =>
  differ(one, other, 'name') ||
  differ(one, other, 'dateOfBirth') ||
  differ(one, other, 'previousName') ||
  without(one.oldPractices, other.oldPractices).length > 0 ||
  without(other.oldPractices, one.oldPractices).length > 0;
