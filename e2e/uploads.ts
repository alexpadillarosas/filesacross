import type { Browser, Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { setting } from './apps';
import { newUploadLink, sign, type Person, type Signer } from './people';
import { button, field } from './screens';
import { expectHeading, inDatabase, inEmailTo, secret } from './steps';

/** A Request that was sent, and how an Old Practice opens it. */
export const VISITOR = setting('FILESACROSS_VISITOR_ORIGIN');
export const CODE = '6-digit code';
export const TYPING = "Check your practice's inbox";
export const OPENED = /^The records of /;
/** Letters and digits that a Reference can have. */
const LETTERS = '29CDFGHJKMNPQRTVWXY';

export interface Sent {
  request: string;
  patient: string;
  /** Of the Old Practice. */
  oldPractice: string;
  address: string;
  grant: string;
  link: string;
  reference: string;
  pack: string;
}

export const newReference = () => {
  const letters = Array.from(
    { length: 6 },
    () => LETTERS[Math.floor(Math.random() * LETTERS.length)] ?? '9',
  ).join('');
  return `${letters.slice(0, 3)}-${letters.slice(3)}`;
};

interface More {
  patient?: string;
  signer?: Signer;
  isUrgent?: boolean;
  /** The names of others that the same signature is for. */
  others?: string[];
  /** So long the link works. One unless it says otherwise. */
  days?: number;
}

/** A Request as it is after it was signed and sent, to an Old Practice of its own. */
export async function newSent(
  browser: Browser,
  practice: string,
  staff: Person,
  label: string,
  more: More = {},
): Promise<Sent> {
  const [pack, request] = [randomUUID(), randomUUID()];
  const address = secret(`records.${label.toLowerCase().replaceAll(' ', '.')}@old.example`);
  const patient = secret(more.patient ?? `Wanted ${label}`);
  const reference = newReference();
  const oldPractice = `Possum ${label}`;
  const person = `(SELECT id FROM core.person WHERE email = '${staff.email}')`;
  const asked = (id: string, name: string, its: string, own: string) => {
    const entry = randomUUID();
    return (
      // As in form.spec.ts, they look like no name of directory.spec.ts.
      'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
      ` VALUES ('${entry}', '${name}', 'Dubbo', 'NSW',` +
      ` '02555${String(Math.random()).slice(2, 7)}', 'https://listing.example/link', false);` +
      ' INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing, address,' +
      ' called_by, called_at, ended_at, needs_second, state)' +
      ` SELECT gen_random_uuid(), '${practice}', id, gen_random_uuid(), phone, listing, '${own}',` +
      ` ${person}, now(), now(), false, 'CONFIRMED' FROM transfers.directory_entry WHERE id = '${entry}';` +
      ` INSERT INTO transfers.directory_address (entry_id, address) VALUES ('${entry}', '${own}');` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at, is_urgent) VALUES ('${id}', '${practice}', '${pack}', '${entry}',` +
      ` '${its}', 'WAITING_FOR_SIGNATURE', now(), now(), ${String(more.isUrgent ?? false)});`
    );
  };
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,' +
      ' patient_email, someone_else_signs, form_id, prepared_by, prepared_at)' +
      ` VALUES ('${pack}', '${practice}', '${patient}', '1961-04-23',` +
      ` '${secret(more.patient ? 'patient@patient.example' : `p.${pack}@patient.example`)}',` +
      ` ${String(more.signer !== undefined)}, '${randomUUID()}', ${person}, now());` +
      asked(request, oldPractice, reference, address) +
      (more.others ?? [])
        .map((name) => asked(randomUUID(), name, newReference(), `${randomUUID()}@old.example`))
        .join(''),
  );
  await sign(browser, practice, pack, more.signer);
  inDatabase(
    `UPDATE transfers.request r SET sent_to = a.address, sent_mark = a.mark` +
      ` FROM transfers.directory_address a WHERE a.entry_id = r.entry_id AND r.id = '${request}';` +
      ` UPDATE transfers.request SET status = 'SENT' WHERE id = '${request}'`,
  );
  const { grant, token } = newUploadLink(practice, request, staff.email, more.days);
  return {
    ...{ request, patient, oldPractice, address, grant, reference, pack },
    link: `${VISITOR}/upload#${token}`,
  };
}

/**
 * From the link in the email up to the Request.
 *
 * @param before the code of an earlier email to the same address
 */
export async function enter(page: Page, sent: Sent, before?: string) {
  await page.goto(sent.link);
  await button(page, 'Send me a code').press('Enter');
  await expectHeading(page, TYPING);
  const code = await codeFor(sent, before);
  await type(page, code);
  await expectHeading(page, OPENED);
  return code;
}

/** As if the email with the link had left, so that somebody has to hear of its end. */
export function emailLeft(practice: string, { request, grant }: Sent) {
  inDatabase(
    'INSERT INTO core.email (id, practice_id, template, about_id, grant_id, state, message_id,' +
      ` valid_until, due_at) VALUES (gen_random_uuid(), '${practice}', 'REQUEST', '${request}',` +
      ` '${grant}', 'SENT', '${randomUUID()}', now(), now())`,
  );
}

export async function codeFor({ address }: Sent, before = 'none'): Promise<string> {
  const known = `${before.slice(0, 3)} ${before.slice(3)}`;
  const pattern = new RegExp(`^Your code is (?!${known})(\\d{3} \\d{3})$`, 'm');
  const code = secret(await inEmailTo(address, pattern));
  return secret(code.replace(' ', ''));
}

export async function type(page: Page, code: string) {
  await field(page, CODE).fill(code);
  await field(page, CODE).press('Enter');
}
