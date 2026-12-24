import type { BrowserContext, Page } from '@playwright/test';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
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
