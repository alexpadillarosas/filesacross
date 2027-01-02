import type { Palette } from '@filesacross/ui-tokens/palettes';
import { asColour } from '@filesacross/ui-tokens/practiceColour';
import { paletteOf } from '../../api/palette';
import type { AustralianState, PracticeDetails, TimeZoneName } from '../../api/practiceDetails';
import { groupPhone, phoneDigits } from '../../shared/phone';

/** The fields as they are on the screen. Empty when nothing is filled in. */
export interface DetailsForm {
  name: string;
  phone: string;
  software: string;
  state: AustralianState | '';
  timeZone: TimeZoneName | '';
  colour: string;
  /** Of the screens of the team, not of any page for patients. */
  palette: Palette | '';
}

export const FIELDS = [
  'name',
  'phone',
  'software',
  'state',
  'timeZone',
  'colour',
  'palette',
] as const;

export const formOf = (details: PracticeDetails): DetailsForm => ({
  name: details.name,
  phone: groupPhone(details.phone ?? ''),
  software: details.software ?? '',
  state: details.state ?? '',
  timeZone: details.timeZone ?? '',
  colour: details.colour ?? '',
  palette: details.palette ? paletteOf(details.palette) : '',
});

/** What the server would make of it: a number, colour or name can be written in several ways. */
function meaning(form: DetailsForm, field: keyof DetailsForm): string {
  const text = form[field];
  switch (field) {
    case 'phone':
      return phoneDigits(text);
    case 'colour':
      return asColour(text) ?? text;
    default:
      return text
        .normalize('NFC')
        .replace(/[\s\p{Z}]+/gu, ' ')
        .replace(/\p{C}/gu, '')
        .trim();
  }
}

const differ = (one: DetailsForm, other: DetailsForm, field: keyof DetailsForm) =>
  meaning(one, field) !== meaning(other, field);

/**
 * What to show after the server has other details than the form began with. What this person changed
 * stays, and everything else is as on the server.
 */
export function merge(typed: DetailsForm, before: DetailsForm, now: DetailsForm): DetailsForm {
  const changed = FIELDS.filter((field) => differ(typed, before, field));
  return { ...now, ...Object.fromEntries(changed.map((field) => [field, typed[field]])) };
}

/** Where this person and somebody else changed the same field to something else. */
export const conflicts = (typed: DetailsForm, before: DetailsForm, now: DetailsForm) =>
  FIELDS.filter(
    (field) =>
      differ(typed, before, field) && differ(now, before, field) && differ(typed, now, field),
  );
