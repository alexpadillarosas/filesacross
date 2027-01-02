import type { SettingName, SettingNow } from '../../api/settings';

/** The ones that are chosen from a list, with their numbers. Each has its words. */
export const CHOICES = {
  WHO_MAY_CONFIRM: [1, 2],
  NO_USB_STICKS: [1, 2],
  ACCEPT_PDF: [1, 2],
  ACCEPT_PNG: [1, 2],
  ACCEPT_JPG: [1, 2],
  ACCEPT_TIFF: [1, 2],
  ACCEPT_XML: [1, 2],
  ACCEPT_ZIP: [1, 2],
} as const satisfies Partial<Record<SettingName, readonly number[]>>;

/** Whether it is one of those. */
export const isChoice = (setting: SettingName): setting is keyof typeof CHOICES =>
  setting in CHOICES;

/** What a person sees before they change one of these. Nothing here follows a new value by itself. */
export const NOTES = [
  'SESSION_LENGTH',
  'REMEMBERED_COMPUTER',
  'REMEMBERED_COMPUTER_OF_SUPER_ADMIN',
  'INVITATION',
  'RESET_LINK',
  'EMAILED_CODE',
  'REMEMBERED_BROWSER',
  'UNSIGNED_REQUEST_KEPT',
  'WHO_MAY_CONFIRM',
  'NO_USB_STICKS',
  'UNSENT_UPLOAD',
  'EMAILED_FORM',
  'UNCONFIRMED_RECORD',
  'INCOMPLETE_LINK',
  'WRONG_PATIENT_KEPT',
] as const satisfies readonly SettingName[];

/** With these, a longer time counts for a form as soon as somebody does something in it. */
const OF_A_FORM: readonly SettingName[] = ['TABLET_IDLE', 'PHONE_IDLE', 'SIGNING_LONGEST'];

/** What a new value does with what runs already. */
export const effectOf = ({ setting, running }: SettingNow) =>
  OF_A_FORM.includes(setting) ? 'OF_A_FORM' : setting === 'LINK_IDLE' ? 'OF_A_LINK' : running;

/**
 * The whole number that somebody typed, also as "5,000" or "5 000". Not "1,5", which can mean
 * something else.
 */
export function numberIn(typed: string): number | undefined {
  const text = typed.normalize('NFKC').trim();
  const isNumber = /^\d{1,9}$/.test(text) || /^[1-9]\d{0,2}([ ,])\d{3}(\1\d{3})?$/.test(text);
  return isNumber ? Number(text.replace(/[ ,]/g, '')) : undefined;
}

/** Whether whoever sees it chose it, instead of following the standard value. */
export const isOwn = (now: SettingNow, isOfPractice: boolean): boolean =>
  now.source === (isOfPractice ? 'PRACTICE' : 'PLATFORM');

/** Only one value is possible. */
export const isFixed = ({ lowest, highest }: SettingNow): boolean => lowest === highest;

const plain = (text: string) => text.normalize('NFKC').toLowerCase();

/** Whether each word is somewhere in it, in any order. */
export const hasWords = (text: string, searched: string): boolean =>
  plain(searched)
    .split(/\s+/)
    .every((word) => plain(text).includes(word));
