import { expect, type Browser, type BrowserContext, type Page } from '@playwright/test';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { setting } from './apps';
import { inDatabase, secret, STAFF } from './steps';

/**
 * People for tests that need no invitation of the only Super Admin, so that they can run at the same
 * time as the others. They are put into the database directly.
 */
export interface Practice {
  id: string;
  name: string;
}

export function newPractice(name: string): Practice {
  const id = randomUUID();
  inDatabase(
    'INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at) VALUES' +
      ` ('${id}', '${secret(name)}', '${name}', '${secret('92999999908')}', '${randomUUID()}', now());` +
      ` INSERT INTO core.practice_product VALUES ('${id}', 'TRANSFERS', true)`,
  );
  return { id, name };
}

export interface Person {
  name: string;
  email: string;
}

/** Somebody who belongs to a practice, and never had a password. */
export function newPerson(practice: Practice, name: string, role: string, more = ''): Person {
  const email = secret(`${name.toLowerCase().replaceAll(' ', '.')}@clinic.example`);
  inDatabase(
    'INSERT INTO core.person (id, email, name, role, practice_id, created_at) VALUES' +
      ` ('${randomUUID()}', '${email}', '${secret(name)}', '${role}', '${practice.id}', now()); ${more}`,
  );
  return { name, email };
}

/** All three checks of a practice count, after a call to this Practice Admin of it. */
export function checkCompletely({ id }: Practice, { email }: Person) {
  const identity = randomUUID();
  const inbox = secret(`inbox.${id}@clinic.example`);
  const check = (kind: string, field: string, value: string) =>
    ` INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at, ${field}, practice_id)` +
    ` SELECT '${identity}', '${kind}', '${randomUUID()}', now(), ${value}, '${id}'` +
    ` FROM core.person WHERE email = '${email}';`;
  inDatabase(
    `UPDATE core.practice SET phone = '0255501999' WHERE id = '${id}';` +
      ' INSERT INTO core.reply_inbox (id, address, state, saved_at, confirmed_at, practice_id)' +
      ` VALUES ('${randomUUID()}', '${inbox}', 'CONFIRMED', now(), now(), '${id}');` +
      ' INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)' +
      ` SELECT '${identity}', identity_version, name, abn, phone, '${inbox}', id` +
      ` FROM core.practice WHERE id = '${id}';` +
      check('ABN', 'register_name', "'Invented Register Name'") +
      check('LISTING', 'listing', "'https://listing.example/invented'") +
      check('CALL', 'practice_admin_id, admin_name, admin_email', 'id, name, email'),
  );
}

/**
 * One that somebody added to the Directory.
 *
 * @param waits whether it looked like an earlier one, so that the Super Admin decides about it
 */
export function newOldPractice(
  practice: Practice,
  { email }: Person,
  name: string,
  phone: string,
  waits = false,
) {
  const id = randomUUID();
  inDatabase(
    'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
      ` VALUES ('${id}', '${name}', 'Dubbo', 'NSW', '${phone}', 'https://listing.example/added', ${String(waits)});` +
      ' INSERT INTO transfers.directory_addition (entry_id, practice_id, added_by, added_at, form_id)' +
      ` SELECT '${id}', '${practice.id}', id, now(), '${randomUUID()}'` +
      ` FROM core.person WHERE email = '${email}'`,
  );
  return id;
}

/** A call by whoever added the Old Practice, so it waits for a second person. */
export function newWaitingCall(practice: Practice, caller: Person, entry: string, address: string) {
  inDatabase(
    'INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing, address,' +
      ' called_by, called_at, needs_second, state)' +
      ` SELECT '${randomUUID()}', '${practice.id}', '${entry}', '${randomUUID()}', e.phone,` +
      ` 'https://listing.example/called', '${secret(address)}', p.id, now(), true, 'WAITING'` +
      ` FROM core.person p, transfers.directory_entry e WHERE p.email = '${caller.email}'` +
      ` AND e.id = '${entry}'`,
  );
}

/** Somebody wants to replace the address of the Old Practice that this Request went to. */
export function newAddressChange(practice: Practice, by: Person, request: string, address: string) {
  inDatabase(
    'INSERT INTO transfers.address_change (id, practice_id, entry_id, form_id, phone, listing,' +
      ' old_address, new_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state)' +
      ` SELECT gen_random_uuid(), '${practice.id}', e.id, gen_random_uuid(), e.phone, e.listing,` +
      ` a.address, '${secret(address)}', a.mark, p.id, now(), now() + interval '1 day',` +
      " now() + interval '7 days', 'PENDING' FROM transfers.request r" +
      ' JOIN transfers.directory_entry e ON e.id = r.entry_id' +
      ' JOIN transfers.directory_address a ON a.entry_id = e.id, core.person p' +
      ` WHERE r.id = '${request}' AND p.email = '${by.email}'`,
  );
}

/** A random text as the server makes them, and its hash in SQL. The server never logs it. */
function newToken() {
  const token = secret(randomBytes(32).toString('base64url'));
  const hash = `'\\x${createHash('sha256').update(token).digest('hex')}'`;
  return { token, hash };
}

/** The link of an invitation to a practice. */
export function invite(practice: Practice, name: string): Person & { link: string } {
  const email = secret(`${name.toLowerCase().replaceAll(' ', '.')}@clinic.example`);
  const { token, hash } = newToken();
  const id = randomUUID();
  const times = "now(), now() + interval '1 day'";
  inDatabase(
    'INSERT INTO core.invitation (id, practice_id, form_id, name, email, role, sent_at, expires_at)' +
      ` VALUES ('${id}', '${practice.id}', '${randomUUID()}', '${secret(name)}', '${email}',` +
      ` 'PRACTICE_ADMIN', ${times});` +
      ' INSERT INTO core.set_up_link (id, practice_id, invitation_id, token_hash, made_at, expires_at)' +
      ` VALUES ('${randomUUID()}', '${practice.id}', '${id}', ${hash}, ${times})`,
  );
  return { name, email, link: `${STAFF}/join#${token}` };
}

/** A link to set up the sign-in of somebody who exists. */
export function linkFor(email: string, page: 'reset' | 'set-up'): string {
  const { token, hash } = newToken();
  inDatabase(
    'INSERT INTO core.set_up_link (id, practice_id, person_id, token_hash, made_at, expires_at)' +
      ` SELECT gen_random_uuid(), practice_id, id, ${hash}, now(), now() + interval '1 hour'` +
      ` FROM core.person WHERE email = '${email}' AND removed_at IS NULL`,
  );
  return `${STAFF}/${page}#${token}`;
}

/** The Upload Link of a Request that was sent. */
export function newUploadLink(practice: string, request: string, sender: string, days = 1) {
  const { token, hash } = newToken();
  const grant = randomUUID();
  inDatabase(
    'INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by, made_at,' +
      ` expires_at, practice_id, basis) SELECT '${grant}', 'UPLOAD', '${request}', ${hash}, 1, p.id, now(),` +
      ` now() + interval '${String(days)} days', '${practice}', r.sent_mark FROM core.person p, transfers.request r` +
      ` WHERE p.email = '${sender}' AND r.id = '${request}'`,
  );
  return { grant, token };
}

/** Who signs a form. Everybody else signs with their own name, too. */
export interface Signer {
  name: string;
  email: string;
  authority: 'PARENT' | 'OTHER';
  words?: string;
}

/**
 * The form of a SigningPack is signed, as the tablet of the practice does it. So the server writes
 * the file, and nothing here knows how.
 */
export async function sign(browser: Browser, practice: string, pack: string, signer?: Signer) {
  const { token, hash } = newToken();
  const form = randomUUID();
  inDatabase(
    'INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at, expires_at,' +
      ` opened_at, confirmed_at, practice_id) SELECT '${form}', 'SIGN_ON_TABLET', '${pack}',` +
      " sha256(gen_random_uuid()::text::bytea), prepared_by, now(), now() + interval '10 minutes'," +
      ` now(), now(), '${practice}' FROM transfers.signing_pack WHERE id = '${pack}';` +
      ' INSERT INTO core.visitor_session (id, grant_id, token_hash, started_at, ends_at, practice_id)' +
      ` VALUES (gen_random_uuid(), '${form}', ${hash}, now(), now() + interval '5 minutes', '${practice}')`,
  );
  const visitor = setting('FILESACROSS_VISITOR_ORIGIN');
  const context = await browser.newContext();
  await context.addCookies([
    {
      ...{ name: '__Host-visitor', value: token, url: visitor },
      ...{ httpOnly: true, secure: true, sameSite: 'Strict' },
    },
  ]);
  // Without a page, because the app closes the form of whoever comes to its first page.
  const path = `${visitor}/api/visitor/forms/${form}`;
  const post = (what: string, body: object) =>
    context.request.post(path + what, {
      headers: { Origin: visitor },
      data: { ...(signer ? { signer } : {}), ...body },
    });
  // Only a form with somebody else in it is asked for again.
  const shown = (await (signer ? post('/who', {}) : context.request.get(path)).then((answer) =>
    answer.json(),
  )) as { says: { fingerprint: string } };
  const signed = await post('/sign', {
    ...{ fingerprint: shown.says.fingerprint, confirmed: true, method: 'DRAWN' },
    strokes: [
      [100, 200, 300, 90, 420, 310, 700, 120],
      [800, 60],
    ],
  });
  expect(signed.status()).toBe(204);
  await context.close();
}

/** Gives a browser a session of somebody, as a sign-in would. */
export async function signInAs(context: BrowserContext, { email }: Pick<Person, 'email'>) {
  const { token, hash } = newToken();
  inDatabase(
    'INSERT INTO core.session (id, practice_id, person_id, token_hash, started_at, expires_at)' +
      ` SELECT gen_random_uuid(), practice_id, id, ${hash}, now(), now() + interval '8 hours'` +
      ` FROM core.person WHERE email = '${email}' AND removed_at IS NULL`,
  );
  await context.addCookies([
    {
      ...{ name: '__Host-session', value: token, url: STAFF },
      ...{ httpOnly: true, secure: true, sameSite: 'Strict' },
    },
  ]);
}

export const backgroundOf = (page: Page) =>
  page.evaluate(() => getComputedStyle(document.body).backgroundColor);
