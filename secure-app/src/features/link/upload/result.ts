import type { TFunction } from 'i18next';
import type { SentRequest } from '../../../api/sentRequest';
import type { Compared } from '../../../api/uploads';
import { dayOf } from '../day';

export type Words = TFunction;

/** Whom the files are about, and who asked for them. */
export interface People {
  practice: SentRequest['practice'];
  patient: { name: string; dateOfBirth?: string | undefined; previousName?: string | undefined };
}

/** What the texts about a file can name. */
export const namesOf = ({ practice, patient }: People) => ({ ...practice, patient: patient.name });

/** Whose the files must be, as the page says it. The server left the previous name out if there is none. */
export const personOf = ({ patient }: People) => ({
  patient: patient.name,
  date: patient.dateOfBirth === undefined ? '' : dayOf(patient.dateOfBirth),
  previous: patient.previousName,
});

/** Once the others were sent, nobody needs to know what a file about somebody else was called. */
export const nameOf = (t: Words, { name }: { name?: string | undefined }) =>
  name ?? t('upload.nameless');

export const isPdf = (name: string) => name.toLowerCase().endsWith('.pdf');

/** What came of comparing a file with the patient, in one line. It never says what was found. */
export function resultOf(t: Words, name: string, compared: Compared, people: People) {
  if (compared === 'MATCHED') {
    return t(isPdf(name) ? 'upload.compared.MATCHED_PDF' : 'upload.compared.MATCHED');
  }
  return t(`upload.compared.${compared}`, namesOf(people));
}
