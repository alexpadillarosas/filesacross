/** The Old Practice opens a Request from the link in the email (Story 3.4). */
import { expect, test, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { expectAccessible, setting } from './apps';
import {
  checkCompletely,
  newUploadLink,
  newPerson,
  newPractice,
  signInAs,
  type Person,
} from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, inDatabase, inEmailTo, secret, STAFF } from './steps';

const VISITOR = setting('FILESACROSS_VISITOR_ORIGIN');
const CODE = '6-digit code';
const TYPING = "Check your practice's inbox";
const OPENED = 'The request is open';
const PHONE = '(02) 5550 1999';
/** Where a Request was opened, its address says only which one it is. */
const ADDRESS = /\/upload#open=[\da-f-]{36}$/;
/** Letters and digits that a Reference can have. */
const LETTERS = '29CDFGHJKMNPQRTVWXY';

interface Sent {
  request: string;
  patient: string;
  /** Of the Old Practice. */
  address: string;
  grant: string;
  link: string;
}

/** A Request as it is after it was sent, to an Old Practice of its own. */
function newSent(practice: string, staff: Person, label: string): Sent {
  const [pack, request, entry] = [randomUUID(), randomUUID(), randomUUID()];
  const address = secret(`records.${label.toLowerCase().replaceAll(' ', '.')}@old.example`);
  const patient = secret(`Wanted ${label}`);
  const letters = Array.from(
    { length: 6 },
    () => LETTERS[Math.floor(Math.random() * LETTERS.length)] ?? '9',
  ).join('');
  const person = `(SELECT id FROM core.person WHERE email = '${staff.email}')`;
  inDatabase(
    // As in form.spec.ts, they look like no name of directory.spec.ts.
    'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
      ` VALUES ('${entry}', 'Possum ${label}', 'Dubbo', 'NSW',` +
      ` '02555${String(Math.random()).slice(2, 7)}', 'https://listing.example/link', false);` +
      ' INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing, address,' +
      ' called_by, called_at, ended_at, needs_second, state)' +
      ` SELECT gen_random_uuid(), '${practice}', id, gen_random_uuid(), phone, listing, '${address}',` +
      ` ${person}, now(), now(), false, 'CONFIRMED' FROM transfers.directory_entry WHERE id = '${entry}';` +
      ` INSERT INTO transfers.directory_address (entry_id, address) VALUES ('${entry}', '${address}');` +
      ' INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,' +
      ' patient_email, someone_else_signs, form_id, prepared_by, prepared_at, signed_at)' +
      ` VALUES ('${pack}', '${practice}', '${patient}', '1961-04-23',` +
      ` '${secret(`p.${pack}@patient.example`)}', false, '${randomUUID()}', ${person}, now(), now());` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at, sent_to) VALUES ('${request}', '${practice}', '${pack}', '${entry}',` +
      ` '${letters.slice(0, 3)}-${letters.slice(3)}', 'WAITING_FOR_SIGNATURE', now(), now(), '${address}');` +
      ` UPDATE transfers.request SET status = 'READY_TO_SEND' WHERE id = '${request}';` +
      ` UPDATE transfers.request SET status = 'SENT' WHERE id = '${request}'`,
  );
  const { grant, token } = newUploadLink(practice, request, staff.email);
  return { request, patient, address, grant, link: `${VISITOR}/upload#${token}` };
}

async function codeFor({ address }: Sent): Promise<string> {
  const code = secret(await inEmailTo(address, /^Your code is (\d{3} \d{3})$/m));
  return secret(code.replace(' ', ''));
}

async function type(page: Page, code: string) {
  await field(page, CODE).fill(code);
  await field(page, CODE).press('Enter');
}

/** As somebody copies it from the email, with spaces, and pastes it with the keyboard or the mouse. */
async function paste(page: Page, text: string) {
  await field(page, CODE).focus();
  // The real clipboard belongs to whoever uses this computer, so the event brings its own.
  const isAllowed = await page.evaluate((pasted) => {
    const clipboardData = new DataTransfer();
    clipboardData.setData('text/plain', pasted);
    const event = new ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true });
    return document.activeElement?.dispatchEvent(event);
  }, text);
  if (isAllowed) {
    await page.keyboard.insertText(text);
  }
}

/** Every browser of these tests has the same address, which all of them may use only 20 times. */
async function typeWrong(page: Page, code: string) {
  inDatabase('DELETE FROM core.network_try');
  await type(page, code);
}

/** At the width of a phone, which a zoom of 200% also gives, nothing is cut off. */
async function expectAccessibleOnPhone(page: Page) {
  const size = page.viewportSize();
  for (const width of [640, 320]) {
    await page.setViewportSize({ width, height: 700 });
    const [inner, whole] = await page.evaluate(() => [
      window.innerWidth,
      document.documentElement.scrollWidth,
    ]);
    expect(whole).toBeLessThanOrEqual(inner);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/** Neither the page, its address nor what the browser keeps for it has any of this. */
async function expectNowhere(page: Page, ...facts: string[]) {
  const all = await page.evaluate(
    () =>
      document.documentElement.outerHTML +
      window.location.href +
      JSON.stringify(localStorage) +
      JSON.stringify(sessionStorage),
  );
  // An ID is made by chance, so any digits can be in it.
  const words = all.replaceAll(/[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}/g, '');
  for (const fact of facts) {
    expect(words).not.toContain(fact);
  }
}

for (const mode of MODES) {
  /** OPEN, RIGHT_CODE, WRONG_CODE, REMEMBER, IDLE and TWO_REQUESTS. */
  test(`two Requests are opened in one browser in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Asking ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const one = newSent(practice.id, staff, `First ${label}`);
    const two = newSent(practice.id, staff, `Second ${label}`);
    const ask = `${practice.name} is asking for a patient's records`;
    const { context, page, mistakes } = await open(browser, mode);
    const token = one.link.split('#')[1] ?? '';

    await test.step('the link says who asks, and nothing about the patient', async () => {
      await page.goto(one.link);
      await expectScreen(page, ask, mode);
      await expect(page).toHaveURL(ADDRESS);
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      await expectNowhere(page, token, one.patient, one.address, '1961');
      await expectAccessibleOnPhone(page);
    });

    await test.step('a code comes by email, and a wrong one is counted', async () => {
      await button(page, 'Send me a code').press('Enter');
      await expectScreen(page, TYPING, mode);
      await expectAccessibleOnPhone(page);
      const code = await codeFor(one);
      await typeWrong(page, code === '000000' ? '111111' : '000000');
      await expect(page.getByText(/^That code isn't right\..* 4 tries left\.$/)).toBeVisible();
      await expect(field(page, CODE)).toBeFocused();
      await expectScreen(page, TYPING, mode);
    });

    const other = await context.newPage();
    await test.step('another window has another Request, and its code opens only that', async () => {
      await other.goto(two.link);
      await expectHeading(other, ask);
      await button(other, 'Send me a code').press('Enter');
      await expectHeading(other, TYPING);
      await typeWrong(page, await codeFor(two));
      await expect(page.getByText(/3 tries left\.$/)).toBeVisible();
      await page.getByRole('checkbox', { name: 'Remember this computer' }).press('Space');
      await type(page, await codeFor(one));
      await expectScreen(page, OPENED, mode);
      await expectHeading(other, TYPING);
      const code = await codeFor(two);
      const pasted = ` ${code.slice(0, 3)} ${code.slice(3)} `;
      await paste(other, pasted);
      await expect(field(other, CODE)).toHaveValue(pasted);
      await field(other, CODE).press('Enter');
      await expectHeading(other, OPENED);
      await expectNowhere(page, token, await codeFor(one), one.patient, '1961');
    });

    await test.step('both stay open when they are loaded again', async () => {
      const addresses = [page.url(), other.url()];
      expect(new Set(addresses).size).toBe(2);
      for (const window of [page, other]) {
        await window.reload();
        await expectHeading(window, OPENED);
      }
      expect([page.url(), other.url()]).toEqual(addresses);
    });

    await test.step('one is closed, and opens again without a code', async () => {
      const leaving = '**/api/visitor/links/*/leave';
      await page.route(leaving, (route) => route.abort('connectionreset'));
      await button(page, 'Close the request').press('Enter');
      await expectScreen(page, 'The request may still be open', mode);
      await page.unroute(leaving);
      await button(page, 'Try again').press('Enter');
      await expectScreen(page, "You've closed the request", mode);
      await expect(page).toHaveURL(`${VISITOR}/upload`);
      await other.reload();
      await expectHeading(other, OPENED);
      await page.goto(one.link);
      await expectHeading(page, OPENED);
    });

    await test.step('one that nobody uses warns, and then closes', async () => {
      const endIn = (seconds: number) => {
        inDatabase(
          `UPDATE core.link_visit SET ends_at = now() + interval '${String(seconds)} seconds'` +
            ` WHERE grant_id = '${two.grant}'`,
        );
      };
      endIn(50);
      await other.reload();
      await expect(other.getByRole('heading', { name: 'Do you need more time?' })).toBeVisible();
      await expectAccessible(other);
      await button(other, 'I need more time').press('Enter');
      await expect(other.getByRole('heading', { name: 'Do you need more time?' })).toHaveCount(0);
      await expectHeading(other, OPENED);
      endIn(4);
      await other.reload();
      await expectScreen(other, 'The request has closed', mode);
      await button(other, 'Open it again').press('Enter');
      await expectScreen(other, 'Please open the link again', mode);
      // The other Request was in use meanwhile.
      await page.reload();
      await expectHeading(page, OPENED);
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** MANY_WRONG, LOCKED, ENDED, SUSPENDED, UNKNOWN and REFERENCE. */
  test(`a link is locked, unlocked and ended in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Locking ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Cy ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Mo ${label}`, 'STAFF');
    const sent = newSent(practice.id, staff, `Third ${label}`);
    const ask = `${practice.name} is asking for a patient's records`;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;

    await test.step('after many wrong codes of others, one more locks the link', async () => {
      await page.goto(sent.link);
      await button(page, 'Send me a code').press('Enter');
      await expectHeading(page, TYPING);
      const code = await codeFor(sent);
      inDatabase(
        'INSERT INTO core.link_try (id, practice_id, grant_id, browser_hash, network_hash, made_at)' +
          ` SELECT gen_random_uuid(), '${practice.id}', '${sent.grant}', sha256(n::text::bytea),` +
          " sha256(('network ' || n)::bytea), now() FROM generate_series(1, 19) n",
      );
      await typeWrong(page, code === '000000' ? '111111' : '000000');
      await expectScreen(page, 'This link is locked', mode);
      await expectAccessibleOnPhone(page);
      await expectNowhere(page, sent.patient);
    });

    await test.step('Staff see it and unlock it', async () => {
      const { page: staffPage } = clinic;
      await signInAs(clinic.context, staff);
      await staffPage.goto(`${STAFF}/requests`);
      await expect(staffPage.getByText('The link is locked', { exact: true })).toBeVisible();
      await expectAccessible(staffPage);
      await staffPage.goto(`${STAFF}/requests/${sent.request}`);
      await expect(staffPage.getByRole('heading', { name: 'The link is locked' })).toBeVisible();
      await expectScreen(staffPage, 'Request', mode);
      await expectAccessibleOnPhone(staffPage);
      await button(staffPage, 'Unlock the link').press('Enter');
      const done = staffPage.getByText(/^The link is unlocked\./);
      await expect(done).toBeFocused();
      await expect(staffPage.getByText('The link was unlocked.', { exact: true })).toBeVisible();
      await expect(staffPage.getByRole('heading', { name: 'The link is locked' })).toHaveCount(0);
      await expectScreen(staffPage, 'Request', mode);
    });

    await test.step('then the same link asks for a new code', async () => {
      await page.goto(sent.link);
      await expectHeading(page, ask);
      await expect(button(page, 'I already have a code')).toHaveCount(0);
    });

    await test.step('it says when it ended, and when the practice is suspended', async () => {
      inDatabase(
        `UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '${sent.request}'`,
      );
      await page.goto(sent.link);
      await expectScreen(page, "This link doesn't work any more", mode);
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      inDatabase(`UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '${practice.id}'`);
      await page.goto(sent.link);
      await expectScreen(page, 'This request is on hold', mode);
      await expectNowhere(page, practice.name, PHONE);
    });

    expect([...visitor.mistakes, ...clinic.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });

  test(`a link that can't be opened says so in ${mode}`, async ({ browser }) => {
    const { context, page, mistakes } = await open(browser, mode);
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expectScreen(page, "This link doesn't work", mode);
    await expect(page).toHaveURL(`${VISITOR}/upload`);
    await page.goto(`${VISITOR}/#reference=7KQ-4TX`);
    await expectScreen(page, 'Please use the link in the email', mode);
    await expect(page).toHaveURL(`${VISITOR}/`);
    await expectNowhere(page, '7KQ');

    await page.route('**/api/visitor/links**', (route) => route.abort('connectionreset'));
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expect(button(page, 'Try again')).toBeVisible();
    await expectScreen(page, 'Opening the request', mode);
    await page.unroute('**/api/visitor/links**');
    await button(page, 'Try again').press('Enter');
    await expectHeading(page, "This link doesn't work");

    await page.addInitScript(() => {
      Object.defineProperty(Navigator.prototype, 'cookieEnabled', { get: () => false });
    });
    await page.goto(`${VISITOR}/`);
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expectScreen(page, 'This browser blocks cookies', mode);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
