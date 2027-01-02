import type { Browser, Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { crc32, deflateSync } from 'node:zlib';
import { setting } from './apps';
import { newUploadLink, sign, type Person, type Signer } from './people';
import { button, field } from './screens';
import { expectHeading, inDatabase, inEmailTo, secret, openAfresh } from './steps';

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
  // As the files of a test write it, too.
  ['1961-04-23', '23/04/1961'].forEach(secret);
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
  await openAfresh(page, sent.link);
  await button(page, 'Send me a code').press('Enter');
  await expectHeading(page, TYPING);
  const code = await codeFor(sent, before);
  await type(page, code);
  await expectHeading(page, OPENED);
  return code;
}

/** As if so many days had gone by since it was sent, and its time was over from now on. */
export function endTime({ grant }: Sent, days = 60) {
  inDatabase(
    // The database lets nobody end a link so early.
    'SET session_replication_role = replica; UPDATE core.access_grant SET expires_at = now(),' +
      ` made_at = now() - interval '${String(days)} days' WHERE id = '${grant}'`,
  );
}

/** As if the email with the link had left, so that somebody has to hear of its end. */
export function emailLeft(practice: string, { request, grant }: Sent) {
  inDatabase(
    'INSERT INTO core.email (id, practice_id, template, about_id, grant_id, state, message_id,' +
      ` valid_until, due_at) VALUES (gen_random_uuid(), '${practice}', 'REQUEST', '${request}',` +
      ` '${grant}', 'SENT', '${randomUUID()}', now(), now())`,
  );
}

/**
 * From now on the server doesn't release what was added so far, so that a test can still do something
 * with it after it was sent. Otherwise that takes half a minute at most. It is as if another server
 * copied the files at this moment.
 */
export function holdRelease(practice: string) {
  inDatabase(
    'UPDATE transfers.delivery SET copying_since = now(), copy_run = gen_random_uuid(),' +
      ` copy_until = now() + interval '1 hour'` +
      ` WHERE practice_id = '${practice}' AND released_at IS NULL`,
  );
}

export function letRelease(practice: string) {
  inDatabase(
    'UPDATE transfers.delivery SET copying_since = NULL, copy_run = NULL, copy_until = NULL' +
      ` WHERE practice_id = '${practice}' AND released_at IS NULL`,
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

/** What a letter says about this patient. */
export const aboutPatient = (patient: string) => `Patient: ${patient}, born 23/04/1961`;

/** An export that says whom it is about. No program of a practice was a model. */
export const xml = (patient: string, born = '1961-04-23') =>
  '<?xml version="1.0"?><inventedExport version="1"><patient>' +
  `<name>${patient}</name><dateOfBirth>${born}</dateOfBirth></patient></inventedExport>`;

/**
 * A PDF of one page, which also holds something. No program of a practice was a model.
 *
 * @param text the line on the page, in plain English letters. Without one it is like a scan
 */
export function pdf(held: Buffer | string = '', text = ''): Buffer {
  const parts: Buffer[] = [Buffer.from('%PDF-1.7\n')];
  const places: number[] = [];
  let length = parts[0]?.length ?? 0;
  const add = (...more: (Buffer | string)[]) => {
    for (const one of more) {
      const bytes = Buffer.from(one);
      parts.push(bytes);
      length += bytes.length;
    }
  };
  const content = Buffer.from(held);
  const line = text && `BT /F1 12 Tf 40 780 Td (${text}) Tj ET`;
  [
    ['<< /Type /Catalog /Pages 2 0 R >>'],
    ['<< /Type /Pages /Kids [3 0 R] /Count 1 >>'],
    [
      '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Held 4 0 R' +
        ' /Contents 5 0 R /Resources << /Font << /F1 6 0 R >> >> >>',
    ],
    [`<< /Length ${String(content.length)} >>\nstream\n`, content, '\nendstream'],
    [`<< /Length ${String(line.length)} >>\nstream\n${line}\nendstream`],
    ['<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>'],
  ].forEach((object, i) => {
    places.push(length);
    add(`${String(i + 1)} 0 obj\n`, ...object, '\nendobj\n');
  });
  const start = length;
  add(
    'xref\n0 7\n0000000000 65535 f \n',
    ...places.map((place) => `${String(place).padStart(10, '0')} 00000 n \n`),
    `trailer\n<< /Size 7 /Root 1 0 R >>\nstartxref\n${String(start)}\n%%EOF\n`,
  );
  return Buffer.concat(parts);
}

/** A picture of one grey point. */
export function png(): Buffer {
  const part = (kind: string, content: Buffer) => {
    const named = Buffer.concat([Buffer.from(kind), content]);
    const [length, sum] = [Buffer.alloc(4), Buffer.alloc(4)];
    length.writeUInt32BE(content.length);
    sum.writeUInt32BE(crc32(named));
    return Buffer.concat([length, named, sum]);
  };
  return Buffer.concat([
    Buffer.from('\x89PNG\r\n\x1a\n', 'latin1'),
    part('IHDR', Buffer.from([0, 0, 0, 1, 0, 0, 0, 1, 8, 0, 0, 0, 0])),
    part('IDAT', deflateSync(Buffer.from([0, 128]))),
    part('IEND', Buffer.alloc(0)),
  ]);
}

/** The same, as a scanner writes it: one page with one strip. */
export function tiff(): Buffer {
  // Each a tag, and its one number of two or four bytes.
  const tags = [
    [256, 1],
    [257, 1],
    [258, 8],
    [259, 1],
    [262, 1],
    [273, 8],
    [277, 1],
    [278, 1],
    [279, 1],
  ].map(([tag = 0, value = 0]) => {
    const one = Buffer.alloc(12);
    one.writeUInt16LE(tag, 0);
    one.writeUInt16LE(4, 2);
    one.writeUInt32LE(1, 4);
    one.writeUInt32LE(value, 8);
    return one;
  });
  // The point lies before the list of tags, which begins at 10.
  const head = Buffer.from([0x49, 0x49, 42, 0, 10, 0, 0, 0, 128, 0, tags.length, 0]);
  return Buffer.concat([head, ...tags, Buffer.alloc(4)]);
}

/** A ZIP with one file in it. */
export function zip(name: string, content: Buffer, { hasPassword = false } = {}): Buffer {
  const inner = Buffer.from(name);
  const about = Buffer.alloc(26);
  about.writeUInt16LE(20, 0);
  about.writeUInt16LE(hasPassword ? 1 : 0, 2);
  // The first day that a ZIP can name.
  about.writeUInt16LE(33, 8);
  about.writeUInt32LE(crc32(content), 10);
  about.writeUInt32LE(content.length, 14);
  about.writeUInt32LE(content.length, 18);
  about.writeUInt16LE(inner.length, 22);
  const file = Buffer.concat([Buffer.from('PK\x03\x04'), about, inner, content]);
  const index = Buffer.concat([
    ...[Buffer.from('PK\x01\x02\x14\x00'), about, Buffer.alloc(14), inner],
  ]);
  const end = Buffer.alloc(18);
  end.writeUInt16LE(1, 4);
  end.writeUInt16LE(1, 6);
  end.writeUInt32LE(index.length, 8);
  end.writeUInt32LE(file.length, 12);
  return Buffer.concat([file, index, Buffer.from('PK\x05\x06'), end]);
}
