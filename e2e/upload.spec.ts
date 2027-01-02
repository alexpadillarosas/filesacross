/**
 * An Old Practice uploads its files to the store and sends them (Story 4.2), and the practice gets them
 * (Story 4.6). The stores run on this computer, and everything else is as in production: the same
 * programs sign each part and copy each file, and the browser sends it straight there.
 */
import {
  expect,
  type BrowserContext,
  type Download,
  type Locator,
  type Page,
  type Route,
} from '@playwright/test';
import { createHash, randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, fromDatabase, inDatabase, inEmailTo, secret, STAFF, tabTo } from './steps';
import {
  aboutPatient,
  codeFor,
  endTime,
  enter,
  holdRelease,
  letRelease,
  newSent,
  OPENED,
  pdf,
  png,
  tiff,
  type,
  xml,
  zip,
} from './uploads';
import { test } from './test';

const STORE = 'https://127.0.0.1:24333/incoming/';
/** Where the practice gets them. */
const RECORDS = 'https://127.0.0.1:24333/records/';
const MB = 1024 * 1024;
/** Of each practice that checkCompletely was told of. */
const PHONE = '(02) 5550 1999';
const SENT = "Your files were sent, and we're checking them. You can close this page.";
const RECEIVED = 'Sent. No USB, no post office.';

// The trace of a failed test is kept, and would hold signed addresses and what is in the files.
test.use({ trace: 'off' });

const chosen = (label: string, name: string) =>
  join('target/e2e/chosen', label.replaceAll(' ', '-'), name);
const sumOf = (path: string) => createHash('sha256').update(readFileSync(path)).digest('hex');

/** The part of a Request with the files that came. The whole page is a section, too, and comes first. */
const recordOn = (page: Page) =>
  page
    .locator('main section')
    .filter({ has: page.getByRole('heading', { name: /'s record is here$/ }) })
    .last();

/** Those that somebody can download. */
const filesOn = (record: Locator) =>
  record.getByRole('listitem').filter({ has: record.page().getByRole('button') });

/** A file on this computer. Its name must be in no log. */
function newFile(label: string, name: string, content: Buffer | string): string {
  const path = chosen(label, name);
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
  secret(name);
  return path;
}

/** With content that can't be made smaller, and a little below the size, so that the parts are full. */
const bigZip = (megabytes: number, patient: string) =>
  zip('invented.pdf', pdf(randomBytes(megabytes * MB - 2048), aboutPatient(patient)));

/** Which parts were sent to the store, and with which address. */
function watch(context: BrowserContext) {
  const parts: { number: string; address: string }[] = [];
  context.on('request', (request) => {
    if (request.url().startsWith(STORE) && request.method() === 'PUT') {
      const asked = new URL(request.url()).searchParams;
      parts.push({ number: asked.get('partNumber') ?? '', address: request.url() });
      secret(asked.get('X-Amz-Signature') ?? '');
      secret(asked.get('uploadId') ?? '');
    }
  });
  return parts;
}

/** With the keyboard, as everything here. */
async function choose(page: Page, name: string, ...paths: string[]) {
  const chooser = page.waitForEvent('filechooser');
  await button(page, name).press('Enter');
  await (await chooser).setFiles(paths);
}

/** The server looks for what it can release every 30 seconds, and the page asks a little later. */
async function received(page: Page, practice: string) {
  letRelease(practice);
  await expect(page.getByRole('heading', { name: RECEIVED })).toBeFocused({ timeout: 120_000 });
}

/** On a small phone, and with text of double size, nothing is wider than the screen. */
async function expectNarrow(page: Page) {
  const size = page.viewportSize();
  await page.setViewportSize({ width: 320, height: 568 });
  const isWide = () =>
    page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(await isWide()).toBeLessThanOrEqual(0);
  await page.evaluate(() => (document.documentElement.style.fontSize = '200%'));
  expect(await isWide()).toBeLessThanOrEqual(0);
  await expectAccessible(page);
  await page.evaluate(() => (document.documentElement.style.fontSize = ''));
  if (size) {
    await page.setViewportSize(size);
  }
}

const arrived = (page: Page, files: number) =>
  expect(
    page.getByText(
      `${String(files)} of ${String(files)} ${files === 1 ? 'file has' : 'files have'} arrived.`,
    ),
  ).toBeVisible({ timeout: 60_000 });

for (const mode of MODES) {
  test(`files are uploaded and sent with the keyboard in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `Files ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const title = `The records of ${sent.patient}`;
    const { context, page, mistakes } = await open(browser, mode);
    const parts = watch(context);
    await enter(page, sent);
    await expect(page.getByText('Drop the records here')).toBeVisible();
    await expectScreen(page, title, mode);

    await test.step('what is missing is said', async () => {
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText('Add at least one file.')).toBeVisible();
      await expect(page.getByText('Type your name.')).toBeVisible();
      await expectAccessible(page);
    });

    await test.step('a refused file is named, and the others arrive', async () => {
      const [large, small, wrong] = [
        newFile(label, 'invented-export-of-everything.zip', bigZip(17, sent.patient)),
        newFile(label, 'invented-letters.PDF', pdf('', aboutPatient(sent.patient))),
        newFile(label, 'invented-record.docx', 'Invented record'),
      ];
      await choose(page, 'Choose files', large, small, wrong);
      await expect(
        page.getByText("invented-record.docx wasn't added. Files of this kind aren't accepted."),
      ).toBeVisible();
      await arrived(page, 2);
      expect(parts.map(({ number }) => number).sort()).toEqual(['1', '1', '2']);
      await expectScreen(page, title, mode);
    });

    await test.step('nobody can read a file, not even with an address that takes one', async () => {
      const [{ address } = { address: '' }] = parts;
      expect((await context.request.get(address)).ok()).toBe(false);
      expect((await context.request.get(address.split('?')[0] ?? '')).status()).toBe(403);
      const other = await context.request.put(address, { data: 'something else' });
      expect(other.ok()).toBe(false);
    });

    await test.step('a file can be dropped, and removed again', async () => {
      const dropped = secret('invented-scan.pdf');
      const data = await page.evaluateHandle(
        ([name, content]) => {
          const transfer = new DataTransfer();
          transfer.items.add(new File([content], name));
          return transfer;
        },
        [dropped, pdf('', aboutPatient(sent.patient)).toString('latin1')] as const,
      );
      await page.locator('[data-choose]').dispatchEvent('drop', { dataTransfer: data });
      await arrived(page, 3);
      await button(page, `Remove ${dropped}`).press('Enter');
      await arrived(page, 2);
      await expect(button(page, 'Add another file')).toBeFocused();
    });

    await test.step('they are sent as one delivery', async () => {
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Summary' }).press('Space');
      await expect(
        page.getByText(
          `${practice.name} asked for the full record. We'll tell them this is a summary.`,
        ),
      ).toBeVisible();
      await expectAccessible(page);
      holdRelease(practice.id);
      await field(page, 'Your name').press('Enter');
      await expect(page.getByText(SENT)).toBeVisible();
      await expect(page.getByText(SENT)).toBeFocused();
      await expect(page.getByText('invented-letters.PDF', { exact: true })).toBeVisible();
      await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(2);
      await expect(button(page, "I can't send this")).toHaveCount(0);
      await expectScreen(page, title, mode);
      // Loaded again, it says the same.
      await page.reload();
      await expect(page.getByText(SENT)).toBeVisible();
      await expect(button(page, 'Send records')).toHaveCount(0);
    });

    await test.step('once the practice has them, the page says so and lists them', async () => {
      await received(page, practice.id);
      const [first = ''] = sent.patient.split(' ');
      await expect(
        page.getByText(
          `${practice.name} has ${first}'s record now. We're emailing a receipt to your practice's inbox.`,
        ),
      ).toBeVisible();
      await expect(page.getByRole('heading', { name: 'What you sent' })).toBeVisible();
      for (const name of ['invented-letters.PDF', 'invented-export-of-everything.zip']) {
        await expect(page.getByRole('listitem').filter({ hasText: name })).toContainText(', sent ');
      }
      await expect(page.getByText('Priya Invented')).toBeVisible();
      await expect(page.getByText(sent.patient)).toHaveCount(0);
      await expect(page.getByRole('heading', { name: 'Left out' })).toHaveCount(0);
      await expectScreen(page, RECEIVED, mode);
      await expectNarrow(page);
    });

    await test.step('a receipt is in the inbox, without the patient, a file or a link', async () => {
      const receipt = await inEmailTo(
        sent.address,
        /^([^\n]+ sent files to [^]+\nFiles: 2\n[^]+)$/m,
      );
      expect(receipt).toContain(`${sent.oldPractice} sent files to ${practice.name}`);
      expect(receipt).toContain(`for the request ${sent.reference} on `);
      expect(receipt).not.toMatch(/Wanted|Priya|invented-|https?:|left out/);
    });

    await test.step('it asks whether it may email, and both answers weigh the same', async () => {
      await expect(page.getByText('May we email you about FilesAcross?')).toBeVisible();
      await expect(page.getByText(sent.address)).toBeVisible();
      const [one, other] = [button(page, 'Yes'), button(page, 'No thanks')];
      await expectSameLooks(one, other);
      const answers = () =>
        fromDatabase(
          `SELECT count(*) FROM core.invitation_answer WHERE practice_id = '${practice.id}'`,
        );
      expect(answers()).toBe('0');
      await tabTo(page, one);
      await tabTo(page, other);
      await one.press('Enter');
      await expect(page.locator(':focus')).toHaveText(
        'Thank you. You can unsubscribe in every email.',
      );
      await expect(page.getByText('May we email you about FilesAcross?')).toHaveCount(0);
      await expectScreen(page, RECEIVED, mode);
      expect(answers()).toBe('1');
    });

    await test.step('Staff download them, and their browser saves each one', async () => {
      const desk = await open(browser, mode);
      await signInAs(desk.context, staff);
      const addresses: string[] = [];
      desk.context.on('request', (request) => {
        if (request.url().startsWith(RECORDS)) {
          addresses.push(request.url());
          secret(new URL(request.url()).searchParams.get('X-Amz-Signature') ?? '');
          expect(request.headers().referer).toBeUndefined();
        }
      });
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      const record = recordOn(desk.page);
      await expect(record.getByRole('heading').first()).toContainText("'s record is here");
      await expect(record).toContainText('Sent by');
      await expect(record).toContainText('Summary.');
      // Two with a button each, and the same two in the list of what is still to download.
      await expect(filesOn(record)).toHaveCount(2);
      await expect(record.getByText('Not downloaded yet')).toHaveCount(2);
      await expect(
        desk.page.getByText('Your practice received 2 files from the Old Practice.'),
      ).toBeVisible();
      await expectScreen(desk.page, 'Request', mode);
      await expectNarrow(desk.page);

      // One, whose button names it for a screen reader.
      const letters = record.getByRole('button', { name: /^Download .*invented-letters\.PDF/ });
      await tabTo(desk.page, letters);
      const one = desk.page.waitForEvent('download');
      await desk.page.keyboard.press('Enter');
      const saved = await one;
      const name = saved.suggestedFilename();
      expect(name).toMatch(new RegExp(`^${sent.reference}-[12]\\.pdf$`));
      expect(sumOf(await saved.path())).toBe(sumOf(chosen(label, 'invented-letters.PDF')));
      await expect(
        record.getByText(
          `${name} was asked for. Look for it in the downloads of your browser. After you've added it to your practice software, delete the copy in your Downloads folder.`,
        ),
      ).toBeVisible();
      await expect(letters).toBeFocused();
      await expect(record.getByText(/^First downloaded on /)).toHaveCount(1);

      // All of them, one after the other.
      const all: Download[] = [];
      desk.page.on('download', (download) => all.push(download));
      await tabTo(desk.page, button(desk.page, 'Download all 2 files'), 'back');
      await desk.page.keyboard.press('Enter');
      await expect(
        record.getByText(
          /^2 files were asked for\. Look for them in the downloads of your browser\./,
        ),
      ).toBeVisible({ timeout: 30_000 });
      await expect(button(desk.page, 'Download all 2 files')).toBeFocused();
      await expect.poll(() => all.length).toBe(2);
      const sums = await Promise.all(all.map(async (file) => sumOf(await file.path())));
      expect(sums.sort()).toEqual(
        ['invented-letters.PDF', 'invented-export-of-everything.zip']
          .map((file) => sumOf(chosen(label, file)))
          .sort(),
      );
      expect(addresses).toHaveLength(3);
      // With who did it, in the History.
      await expect(
        desk.page
          .getByRole('listitem')
          .filter({ hasText: /^File [12] was downloaded\./ })
          .filter({ hasText: staff.name }),
      ).toHaveCount(3);
      await expectScreen(desk.page, 'Request', mode);
      // Every file was downloaded, so somebody can confirm them: requests.spec.ts does.
      await expect(desk.page.getByRole('button', { name: /^Yes, all are / })).toBeVisible();

      // No name of a file or of a person is anywhere outside the page, and the page is still there.
      expect(desk.page.url()).toBe(`${STAFF}/requests/${sent.request}`);
      const kept = await desk.page.evaluate(() =>
        JSON.stringify([
          Object.entries(localStorage),
          Object.entries(sessionStorage),
          history.state as unknown,
          document.title,
        ]),
      );
      const searched = decodeURIComponent(addresses.join('\n')) + kept;
      expect(searched).not.toMatch(/invented-|Priya|Wanted/);
      expect(searched).not.toContain(sent.patient);
      const entries = fromDatabase(
        `SELECT string_agg(h::text, ' ') FROM core.history h WHERE practice_id = '${practice.id}'`,
      );
      expect(entries).not.toMatch(/invented-|Priya|Wanted|X-Amz/);
      expect(desk.mistakes).toEqual([]);
      await desk.context.close();
    });

    await test.step('loaded again, it says no more than that they were received', async () => {
      await page.reload();
      await expect(page.getByRole('heading', { name: RECEIVED })).toBeFocused();
      await expect(
        page.getByText(
          `${practice.name} has your files now. We're emailing a receipt to your practice's inbox.`,
        ),
      ).toBeVisible();
      await expect(page.getByText(/invented-|What you sent|May we email/)).toHaveCount(0);
      await expect(page.getByText('Priya')).toHaveCount(0);
      await expectScreen(page, RECEIVED, mode);
      // Nobody else hears it, also with the link of the email.
      const nobody = await open(browser, mode);
      await nobody.page.goto(sent.link);
      await expectHeading(nobody.page, "This link doesn't work any more");
      await nobody.context.close();
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** The harmless text with which everybody tries scanners. In parts, so that none finds it here. */
const virus = () =>
  ['X5O!P%@AP[4\\PZX54(P^)7CC)7}', '$EICAR-STANDARD-', 'ANTIVIRUS-TEST-FILE!$H+H*'].join('');

for (const mode of MODES) {
  test(`refused files are replaced or left out with the keyboard in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `Refused ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const title = `The records of ${sent.patient}`;
    const { context, page, mistakes } = await open(browser, mode);
    await enter(page, sent);
    const mine = () => pdf('', aboutPatient(sent.patient));
    const right: Record<string, Buffer | string> = {
      zip: zip('a.pdf', mine()),
      xml: xml(sent.patient),
    };
    const refused = () =>
      fromDatabase(
        `SELECT count(*) || ' ' || count(left_out_at) FROM core.refused_file
          WHERE practice_id = '${practice.id}'`,
      );

    await test.step('each file gets its result by itself', async () => {
      await choose(
        page,
        'Choose files',
        newFile(label, 'invented-good.pdf', mine()),
        newFile(label, 'invented-virus.pdf', pdf(virus())),
        newFile(label, 'invented-locked.zip', zip('a.pdf', pdf(), { hasPassword: true })),
        newFile(label, 'invented-program.zip', zip(secret('invented-tool.exe'), Buffer.from('MZ'))),
        newFile(label, 'invented-other.xml', xml(secret('Ottoline Quokkasson'))),
      );
      for (const words of [
        'No viruses found',
        'Name and date of birth found',
        'Not accepted: this file seems to be for a different patient',
        `We deleted it. Choose ${sent.patient}'s file. If the name or date of birth in this request is wrong, phone ${practice.name} on ${PHONE}.`,
        'Not accepted: we found a virus',
        'Not accepted: this ZIP has a password',
        "Not accepted: we don't take this kind of file",
        'The problem is in "invented-tool.exe". Take it out of the ZIP, then add the ZIP again.',
      ]) {
        await expect(page.getByText(words, { exact: true })).toBeVisible({ timeout: 60_000 });
      }
      expect(refused()).toBe('4 0');
      await expect(page.getByText('Quokkasson')).toHaveCount(0);
      // What was found is nowhere, and only that it was somebody else.
      const all = ['core.incoming_file', 'core.refused_file', 'core.history', 'core.email'];
      const rows = all.map((table) => `SELECT one::text AS row FROM ${table} one`);
      const count = (words: string) =>
        fromDatabase(
          `SELECT count(*) FROM (${rows.join(' UNION ALL ')}) a WHERE row LIKE '%${words}%'`,
        );
      expect(count('Quokkasson')).toBe('0');
      expect(count('invented-other.xml')).not.toBe('0');
      // The practice that asks may have a wrong name or date of birth in its Request.
      const desk = await open(browser, mode);
      await signInAs(desk.context, staff);
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(
        desk.page.getByText(
          /^A file wasn't accepted, because it seemed to be for another patient\. Compare /,
        ),
      ).toBeVisible();
      await expect(desk.page.getByText(/invented-|Quokkasson/)).toHaveCount(0);
      await expectScreen(desk.page, 'Request', mode);
      expect(desk.mistakes).toEqual([]);
      await desk.context.close();
      // On a phone, nothing is wider than the screen.
      const size = page.viewportSize();
      await page.setViewportSize({ width: 320, height: 568 });
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
      ).toBeLessThanOrEqual(0);
      await expectAccessible(page);
      if (size) {
        await page.setViewportSize(size);
      }
      await expectScreen(page, title, mode);
    });

    await test.step('Send says what to do', async () => {
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      await button(page, 'Send records').press('Enter');
      await expect(
        page.getByText('Replace the refused file, or choose "Continue without it".'),
      ).toBeVisible();
    });

    await test.step('another file takes the place of one', async () => {
      for (const name of ['invented-virus.pdf', 'invented-program.zip', 'invented-other.xml']) {
        await choose(
          page,
          `Choose another file: ${name}`,
          newFile(label, `better-${name}`, right[name.slice(-3)] ?? mine()),
        );
        await expect(button(page, `Choose another file: ${name}`)).toHaveCount(0);
      }
      await expect(page.getByText('Name and date of birth match', { exact: true })).toHaveCount(2, {
        timeout: 60_000,
      });
      await expect(page.getByText('Name and date of birth found', { exact: true })).toHaveCount(2, {
        timeout: 60_000,
      });
      expect(refused()).toBe('1 0');
    });

    await test.step('the last one is left out', async () => {
      const without = button(page, 'Continue without it: invented-locked.zip');
      await without.press('Enter');
      const dialog = page.getByRole('dialog', { name: 'The record will be incomplete' });
      await expect(dialog).toBeVisible();
      await expectAccessible(page);
      await page.keyboard.press('Escape');
      await expect(dialog).toHaveCount(0);
      await expect(without).toBeFocused();
      await without.press('Enter');
      await dialog.getByRole('button', { name: 'Leave it out' }).press('Enter');
      const box = page.locator(':focus');
      await expect(box).toContainText('This record is incomplete');
      await expect(box).toContainText('invented-locked.zip was left out.');
      expect(refused()).toBe('1 1');
      await expectScreen(page, title, mode);
    });

    await test.step('the others are sent', async () => {
      holdRelease(practice.id);
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(4);
      const left = page.getByText('invented-locked.zip was left out.');
      await expect(left).toContainText('Not accepted: this ZIP has a password');
      await expect(left).toContainText(practice.name);
      await expect(page.getByText('This record is incomplete')).toBeVisible();
      await expectScreen(page, title, mode);
    });

    await test.step('once the practice has them, the page says what is missing', async () => {
      await received(page, practice.id);
      const files = page.getByRole('listitem');
      await expect(files.filter({ hasText: ', sent ' })).toHaveCount(4);
      await expect(page.getByRole('heading', { name: 'Left out' })).toBeVisible();
      await expect(files.filter({ hasText: 'invented-locked.zip' })).toContainText(
        'Not accepted: this ZIP has a password',
      );
      await expect(
        page.getByText(`${practice.name} knows that a file was left out.`, { exact: true }),
      ).toBeVisible();
      // The link isn't over, so nobody is asked about other emails yet.
      await expect(page.getByText(/^You can also do this later\. Your link stays /)).toBeVisible();
      await expect(page.getByText('May we email you about FilesAcross?')).toHaveCount(0);
      await expectScreen(page, RECEIVED, mode);
      await expectNarrow(page);
      const desk = await open(browser, mode);
      await signInAs(desk.context, staff);
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(
        desk.page.getByText('Incomplete: 1 file was left out: 1 with a password.'),
      ).toBeVisible();
      await expect(
        desk.page.getByText(/ can add the missing file until the end of .+\.$/),
      ).toBeVisible();
      await expect(desk.page.getByText('invented-locked')).toHaveCount(0);
      await expectScreen(desk.page, 'Request', mode);
      expect(desk.mistakes).toEqual([]);
      await desk.context.close();
    });

    await test.step('the missing file is added on the same page', async () => {
      await tabTo(page, button(page, 'Add the missing file'));
      await page.keyboard.press('Enter');
      const adding = `Add the missing file to ${sent.patient}'s record`;
      await expect(page.getByRole('heading', { name: adding })).toBeFocused();
      await expect(page.getByText('Possum')).toHaveCount(0);
      await expectScreen(page, adding, mode);
      await expectNarrow(page);
      await tabTo(page, button(page, 'Send missing file'));
      await page.keyboard.press('Enter');
      await expect(page.getByText('Add the missing file first.')).toBeVisible();
      await expectAccessible(page);
      await choose(page, 'Choose files', newFile(label, 'invented-unlocked.pdf', mine()));
      await arrived(page, 1);
      await field(page, 'Your name').fill('Priya Invented');
      holdRelease(practice.id);
      await tabTo(page, button(page, 'Send missing file'));
      await page.keyboard.press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await expectScreen(page, adding, mode);
      letRelease(practice.id);
      await expect(page.getByRole('heading', { name: 'Missing file sent' })).toBeFocused({
        timeout: 120_000,
      });
      await expect(
        page.getByText(`${practice.name} has been told that the record is complete now.`, {
          exact: false,
        }),
      ).toBeVisible();
      await expect(page.getByText('invented-locked')).toHaveCount(0);
      await expectScreen(page, 'Missing file sent', mode);
      await expectNarrow(page);
      await button(page, 'No thanks').press('Enter');
      await expect(page.getByText('You can close this page.')).toBeFocused();
      await expect(page.getByText('May we email you about FilesAcross?')).toHaveCount(0);
      expect(
        fromDatabase(
          `SELECT count(*) FROM core.invitation_answer WHERE practice_id = '${practice.id}'`,
        ),
      ).toBe('0');
      expect(refused()).toBe('0 0');
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** With an ending of four characters, no name that is taken is longer. */
const long = (name: string) => `${name}-${'x'.repeat(195 - name.length)}`;

for (const mode of MODES) {
  test(`missing files are added some days later with the keyboard in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const label = `Adding ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const adding = `Add the missing files to ${sent.patient}'s record`;
    const mine = (held: string) => pdf(held, aboutPatient(sent.patient));
    const first = `${long('invented-first')}.pdf`;
    const locked = ['a', 'b'].map((letter) => `${long(`invented-${letter}-locked`)}.zip`);
    let before = '';

    await test.step('the record arrives without two of its files', async () => {
      const { context, page, mistakes } = await open(browser, mode);
      before = await enter(page, sent);
      await choose(
        page,
        'Choose files',
        newFile(label, first, mine('')),
        ...locked.map((name) =>
          newFile(label, name, zip('a.pdf', pdf(name), { hasPassword: true })),
        ),
      );
      for (const name of locked) {
        await button(page, `Continue without it: ${name}`).press('Enter', { timeout: 60_000 });
        await page
          .getByRole('dialog', { name: 'The record will be incomplete' })
          .getByRole('button', { name: 'Leave it out' })
          .press('Enter');
        await expect(page.getByText(`${name} was left out.`)).toBeVisible();
      }
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      await expect(page.getByText('No viruses found', { exact: true })).toBeVisible({
        timeout: 60_000,
      });
      holdRelease(practice.id);
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await received(page, practice.id);
      await expect(button(page, 'Add the missing files')).toBeVisible();
      await expectScreen(page, RECEIVED, mode);
      await expectNarrow(page);
      expect(mistakes).toEqual([]);
      await context.close();
    });

    await test.step('the receipt says until when, and how without that email', async () => {
      const receipt = await inEmailTo(sent.address, /^([^\n]+ sent files to [^]+left out[^]+)$/m);
      expect(receipt).toMatch(
        /You can still add it until the end of \d+ \w+ \d{4}\. Open the link /,
      );
      // Exactly as it must be typed.
      expect(receipt).toContain(`Go to secure.filesacross.com and type ${sent.reference}.`);
      expect(receipt).not.toMatch(/Wanted|Priya|invented-|https?:/);
    });

    const { context, page, mistakes } = await open(browser, mode);
    const desk = await open(browser, mode);
    await signInAs(desk.context, staff);

    await test.step('nothing is shown before the code', async () => {
      await page.goto(sent.link);
      await expect(button(page, 'Send me a code')).toBeVisible();
      await expect(page.getByText(/invented-|missing|Wanted/)).toHaveCount(0);
      await button(page, 'Send me a code').press('Enter');
      await type(page, await codeFor(sent, before));
      await expectHeading(page, adding);
      await expect(page.getByRole('listitem').filter({ hasText: first })).toBeVisible();
      for (const name of locked) {
        await expect(page.getByRole('listitem').filter({ hasText: name })).toContainText(
          'Not accepted: this ZIP has a password',
        );
      }
      await expect(page.getByRole('button', { name: /invented-/ })).toHaveCount(0);
      await expect(page.getByRole('link', { name: /invented-/ })).toHaveCount(0);
      await expect(page.getByRole('radio')).toHaveCount(0);
      await expect(
        page.getByText(
          'Add everything that is missing before you send. This link closes once the files have arrived, unless one is left out again.',
        ),
      ).toBeVisible();
      await expectScreen(page, adding, mode);
      await expectNarrow(page);
    });

    await test.step('both are sent, and Staff are warned before they delete them', async () => {
      await choose(
        page,
        'Choose files',
        newFile(label, 'invented-second.pdf', mine('second')),
        newFile(label, 'invented-third.pdf', mine('the third')),
      );
      await arrived(page, 2);
      await field(page, 'Your name').fill('Priya Invented');
      holdRelease(practice.id);
      await tabTo(page, button(page, 'Send 2 missing files'));
      await page.keyboard.press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await expectScreen(page, adding, mode);

      inDatabase(
        'UPDATE core.incoming_file SET first_downloaded_at = now()' +
          ` WHERE practice_id = '${practice.id}' AND state = 'PASSED'`,
      );
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(
        desk.page.getByText(/ sent 2 more files on .+\. We're checking them now\.$/),
      ).toBeVisible();
      await expect(desk.page.getByText('invented-second')).toHaveCount(0);
      await expectScreen(desk.page, 'Request', mode);
      const warning = desk.page.getByText(
        "New files are being checked. If you go on, we delete them, and you won't get them.",
        { exact: false },
      );
      const wait = button(desk.page, 'Wait for the files');

      // Both ways: to confirm what is there, and to ask for more.
      const yes = desk.page.getByRole('button', { name: /^Yes, it is / });
      await tabTo(desk.page, yes);
      await desk.page.keyboard.press('Enter');
      await expect(warning).toBeVisible();
      await expect(wait).toBeFocused();
      await expect(button(desk.page, 'Confirm and delete')).toHaveCount(0);
      await expect(button(desk.page, 'Delete them and go on')).toBeVisible();
      await expectScreen(desk.page, 'Request', mode);
      await expectNarrow(desk.page);
      await desk.page.keyboard.press('Enter');
      await expect(warning).toHaveCount(0);
      await expect(yes).toBeFocused();
      expect(
        fromDatabase(
          `SELECT count(*) FROM core.incoming_file WHERE practice_id = '${practice.id}' AND state <> 'REMOVING'`,
        ),
      ).toBe('3');
    });

    await test.step('what was sent in time is checked after the last day, too', async () => {
      inDatabase(
        'SET session_replication_role = replica; UPDATE core.access_grant SET' +
          " adding_from = now() - interval '8 days', adding_until = now()," +
          ` made_at = now() - interval '9 days' WHERE id = '${sent.grant}'`,
      );
      await page.reload();
      await expectHeading(page, "We're checking the missing files");
      await expect(page.getByText(/Your link works until/)).toHaveCount(0);
      await expectScreen(page, "We're checking the missing files", mode);
      await expectNarrow(page);
      letRelease(practice.id);
      await expect(page.getByRole('heading', { name: 'Missing files sent' })).toBeFocused({
        timeout: 120_000,
      });
      // Both came, and the page says no more than that somebody has to look.
      await expectScreen(page, 'Missing files sent', mode);
      await expectNarrow(page);
      await desk.page.reload();
      await expect(desk.page.getByRole('heading', { level: 3, name: /^Files of / })).toHaveCount(2);
      await expectScreen(desk.page, 'Request', mode);
      const nobody = await open(browser, mode);
      await nobody.page.goto(sent.link);
      await expectHeading(nobody.page, "This link doesn't work any more");
      await nobody.context.close();
      expect(
        fromDatabase(`SELECT count(*) FROM core.refused_file WHERE practice_id = '${practice.id}'`),
      ).toBe('0');
    });
    expect(mistakes).toEqual([]);
    expect(desk.mistakes).toEqual([]);
    await context.close();
    await desk.context.close();
  });
}

/** As if the scanner had found something later. Here it can't be told when to answer. */
const refuse = (practice: string, name: string) => {
  inDatabase(
    'INSERT INTO core.refused_file (id, subject_id, name, size, why, refused_at, practice_id)' +
      " SELECT id, subject_id, name, size, 'VIRUS', now(), practice_id FROM core.incoming_file" +
      ` WHERE practice_id = '${practice}' AND name = '${name}' AND state = 'CLEARED';` +
      " UPDATE core.incoming_file SET state = 'REMOVING', removing_since = now(), next_try = now()" +
      ` WHERE practice_id = '${practice}' AND name = '${name}' AND state = 'CLEARED'`,
  );
};

for (const mode of MODES) {
  test(`files that are refused after they were sent are answered about with the keyboard in ${mode}`, async ({
    browser,
  }, { project }) => {
    test.setTimeout(300_000);
    const label = `Later ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const title = `The records of ${sent.patient}`;
    const { context, page, mistakes } = await open(browser, mode);
    const desk = await open(browser, mode);
    await signInAs(desk.context, staff);
    const seenByStaff = async (words: string | RegExp) => {
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(
        desk.page.getByRole('heading', { name: 'Files of the Old Practice' }),
      ).toBeVisible();
      await expect(desk.page.getByText(words)).toBeVisible();
      await expect(desk.page.getByText('invented-')).toHaveCount(0);
      await expectScreen(desk.page, 'Request', mode);
    };
    const mine = (held: string) => pdf(held, aboutPatient(sent.patient));
    const passed = (files: number) =>
      expect(page.getByText('No viruses found', { exact: true })).toHaveCount(files, {
        timeout: 60_000,
      });
    const send = async () => {
      holdRelease(practice.id);
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
    };
    await enter(page, sent);

    await test.step('one is refused, and the page asks', async () => {
      await choose(
        page,
        'Choose files',
        newFile(label, 'invented-first.pdf', mine('')),
        newFile(label, 'invented-second.pdf', mine('second')),
        newFile(label, 'invented-third.pdf', mine('the third')),
      );
      await passed(3);
      await send();
      refuse(practice.id, 'invented-second.pdf');
      await page.reload();
      await expect(
        page.getByText("We couldn't accept 1 of your files. Send the others, or replace it."),
      ).toBeVisible();
      await expect(page.getByText('Not accepted: we found a virus')).toBeVisible();
      await expect(page.getByText(SENT)).toHaveCount(0);
      await expectScreen(page, title, mode);
      await seenByStaff('The Old Practice must answer a question about 1 file.');
    });

    await test.step('it is replaced, and the others keep their results', async () => {
      await button(page, 'Replace files').press('Enter');
      await expect(page.locator(':focus')).toContainText('invented-second.pdf');
      await passed(2);
      await expectScreen(page, title, mode);
      await choose(
        page,
        'Choose another file: invented-second.pdf',
        newFile(label, 'invented-better.pdf', mine('better')),
      );
      await passed(3);
      await send();
    });

    await test.step('the others are sent without one', async () => {
      refuse(practice.id, 'invented-better.pdf');
      await page.reload();
      await button(page, 'Send the others').press('Enter');
      const dialog = page.getByRole('dialog', { name: 'The record will be incomplete' });
      await expect(dialog).toContainText("invented-better.pdf won't be sent.");
      await expectAccessible(page);
      await page.keyboard.press('Escape');
      await expect(button(page, 'Send the others')).toBeFocused();
      await button(page, 'Send the others').press('Enter');
      await dialog.getByRole('button', { name: 'Send the others' }).press('Enter');
      const box = page.locator(':focus');
      await expect(box).toContainText('This record is incomplete');
      await expect(box).toContainText('invented-better.pdf was left out.');
      await expect(page.getByText(SENT)).toBeVisible();
      await expectScreen(page, title, mode);
      await seenByStaff(/^Files were sent on .+ and are being checked\.$/);
    });

    await test.step('when none is left, both are told, and it can be sent again', async () => {
      refuse(practice.id, 'invented-first.pdf');
      refuse(practice.id, 'invented-third.pdf');
      await page.reload();
      const words = "We couldn't accept your files. Please add them again.";
      await expect(page.getByText(words)).toBeVisible();
      // The server looks for that every 30 seconds, and the page asks it.
      await expect(button(page, 'Send records')).toBeVisible({ timeout: 90_000 });
      await expect(page.getByText(words)).toBeVisible();
      await expect(page.getByText(/We have your files|Your files were sent/)).toHaveCount(0);
      await expectScreen(page, title, mode);
      // Those of this time that they were sent, also the one that was left out.
      await seenByStaff(/^The files weren't accepted: 3 with a virus\. The Old Practice /);
    });
    expect(mistakes).toEqual([]);
    expect(desk.mistakes).toEqual([]);
    await context.close();
    await desk.context.close();
  });
}

for (const mode of MODES) {
  test(`what was begun in time is finished with the keyboard in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `Finishing ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const title = `The records of ${sent.patient}`;
    const { context, page, mistakes } = await open(browser, mode);
    await enter(page, sent);
    const rest = newFile(label, 'invented-rest.pdf', pdf('the rest'));
    const over = page.getByText(
      /^The time for this request is over\. You can still send the files/,
    );

    await test.step('one file is there, one is refused, and one stops on its way', async () => {
      await choose(
        page,
        'Choose files',
        newFile(label, 'invented-first.pdf', pdf()),
        newFile(label, 'invented-locked.zip', zip('a.pdf', pdf(), { hasPassword: true })),
      );
      await expect(page.getByText('No viruses found', { exact: true })).toBeVisible({
        timeout: 60_000,
      });
      await expect(
        page.getByText('Not accepted: this ZIP has a password', { exact: true }),
      ).toBeVisible({
        timeout: 60_000,
      });
      await context.route(`${STORE}**`, () => undefined);
      const asking = context.waitForEvent('request', (one) => one.url().startsWith(STORE));
      await choose(page, 'Add another file', rest);
      await asking;
      endTime(sent);
      page.once('dialog', (dialog) => void dialog.accept());
      await page.reload();
      // Only now: a browser can still send what was held back, as long as its page is there.
      await context.unrouteAll({ behavior: 'ignoreErrors' });
    });

    await test.step('the page says until when, and only the same file goes on', async () => {
      await expect(over).toBeVisible();
      await expect(button(page, 'Choose another file: invented-locked.zip')).toHaveCount(0);
      await expect(button(page, 'Add another file')).toHaveCount(0);
      await expectScreen(page, title, mode);
      await button(page, 'Remove invented-first.pdf').press('Enter');
      const dialog = page.getByRole('dialog', { name: 'Remove this file?' });
      await expect(dialog).toContainText('no other file can take its place.');
      await expectAccessible(page);
      await dialog.getByRole('button', { name: 'Keep the file' }).press('Enter');
      await expect(dialog).toHaveCount(0);
      await expect(button(page, 'Remove invented-first.pdf')).toBeFocused();
      const size = page.viewportSize();
      await page.setViewportSize({ width: 320, height: 568 });
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
      ).toBeLessThanOrEqual(0);
      await expectAccessible(page);
      if (size) {
        await page.setViewportSize(size);
      }
      await choose(page, 'Choose the same file again', newFile(label, 'invented-new.pdf', pdf()));
      await expect(
        page.getByText("invented-new.pdf wasn't added, because the time for this request is over."),
      ).toBeVisible();
      await choose(page, 'Choose the same file again', rest);
      await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(2, {
        timeout: 60_000,
      });
      await expect(button(page, 'Choose the same file again')).toHaveCount(0);
    });

    await test.step('the refused one is left out, and the others are sent', async () => {
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      await button(page, 'Send records').press('Enter');
      await expect(
        page.getByText('Choose "Continue without it" for the refused file.'),
      ).toBeVisible();
      await expectScreen(page, title, mode);
      await button(page, 'Continue without it: invented-locked.zip').press('Enter');
      const dialog = page.getByRole('dialog', { name: 'The record will be incomplete' });
      await expectAccessible(page);
      await dialog.getByRole('button', { name: 'Leave it out' }).press('Enter');
      await expect(page.locator(':focus')).toContainText('invented-locked.zip was left out.');
      // Whoever began in time still says whose the files are that nobody else can tell.
      for (const name of ['invented-first.pdf', 'invented-rest.pdf']) {
        await button(page, `I've opened it: ${name}`).press('Enter');
        await button(page, yes(sent.patient, name)).press('Enter');
        await expect(button(page, `Change: ${name}`)).toBeFocused();
      }
      // One of them is refused later, so none is released before that.
      holdRelease(practice.id);
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await expectScreen(page, title, mode);
      expect(
        fromDatabase(`SELECT status FROM transfers.request WHERE id = '${sent.request}'`),
      ).toBe('BEING_CHECKED');
    });

    await test.step('one that is refused later can only be left out', async () => {
      refuse(practice.id, 'invented-rest.pdf');
      await page.reload();
      await expect(
        page.getByText(/^We couldn't accept 1 of your files\. The time for this request is over/),
      ).toBeVisible();
      await expect(button(page, 'Replace files')).toHaveCount(0);
      await expectScreen(page, title, mode);
      await button(page, 'Send the others').press('Enter');
      const dialog = page.getByRole('dialog', { name: 'The record will be incomplete' });
      await expect(dialog.getByRole('button', { name: 'Replace files' })).toHaveCount(0);
      await expectAccessible(page);
      await dialog.getByRole('button', { name: 'Send the others' }).press('Enter');
      await expect(page.getByText(SENT)).toBeVisible();
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

test('a virus in a ZIP that is found after Send is asked about', async ({ browser }, {
  project,
}) => {
  if (project.name !== 'running') {
    // It depends on the server, not on the browser.
    return;
  }
  test.setTimeout(180_000);
  const label = `Meanwhile ${project.name}`;
  const practice = newPractice(`${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
  const sent = await newSent(browser, practice.id, staff, label);
  const { context, page, mistakes } = await open(browser, 'light');
  await enter(page, sent);
  await field(page, 'Your name').fill('Priya Invented');
  await page.getByRole('radio', { name: 'Full record' }).press('Space');
  await choose(
    page,
    'Choose files',
    newFile(label, 'invented-fine.pdf', pdf('', aboutPatient(sent.patient))),
    newFile(label, 'invented-export.zip', zip('a.pdf', pdf(virus()))),
  );
  await arrived(page, 2);
  holdRelease(practice.id);
  // Nobody waits for the checks. The stand-in for the scanner needs some seconds for a virus.
  await button(page, 'Send records').press('Enter');
  await expect(page.getByText(SENT)).toBeFocused();
  await expect(page.getByText('Checking the file…')).not.toHaveCount(0);
  await expect(
    page.getByText("We couldn't accept 1 of your files. Send the others, or replace it."),
  ).toBeVisible({ timeout: 60_000 });
  await expect(page.getByText('Not accepted: we found a virus', { exact: true })).toBeVisible();
  await expect(page.getByText('No viruses found', { exact: true })).toBeVisible({
    timeout: 60_000,
  });
  await button(page, 'Send the others').press('Enter');
  const dialog = page.getByRole('dialog', { name: 'The record will be incomplete' });
  await expect(dialog).toContainText("invented-export.zip won't be sent.");
  await dialog.getByRole('button', { name: 'Send the others' }).press('Enter');
  await expect(page.locator(':focus')).toContainText('invented-export.zip was left out.');
  expect(
    fromDatabase(
      `SELECT string_agg(type, ' ' ORDER BY happened_at, ctid) FROM core.history
        WHERE subject_id = '${sent.request}' AND type LIKE 'FILES%'`,
    ),
  ).toBe('FILES_REFUSED FILES_LEFT_OUT');
  expect(mistakes).toEqual([]);
  await context.close();
});

test('pictures and an unknown export are asked about', async ({ browser }, { project }) => {
  if (project.name !== 'running') {
    // It depends on the server, not on the browser.
    return;
  }
  const label = `Kinds ${project.name}`;
  const practice = newPractice(`${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
  const sent = await newSent(browser, practice.id, staff, label);
  const { context, page, mistakes } = await open(browser, 'light');
  await enter(page, sent);
  await choose(
    page,
    'Choose files',
    newFile(label, 'invented-photo.png', png()),
    newFile(label, 'invented-scan.tiff', tiff()),
    newFile(
      label,
      'invented-export.xml',
      '<?xml version="1.0"?><ClinicalDocument><title>Invented</title></ClinicalDocument>',
    ),
  );
  await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(3, {
    timeout: 60_000,
  });
  await expect(page.getByText('Please check this file yourself', { exact: true })).toHaveCount(2);
  await expect(
    page.getByText(`We couldn't find ${sent.patient}'s name and date of birth`, { exact: true }),
  ).toBeVisible();
  await field(page, 'Your name').fill('Priya Invented');
  await page.getByRole('radio', { name: 'Full record' }).press('Space');
  await button(page, 'Send records').press('Enter');
  await expect(page.getByText('Open the marked file and say whose it is.')).toBeVisible();
  await expect(page.getByText('Open the file first.')).toHaveCount(3);
  await expect(page.getByText(SENT)).toHaveCount(0);
  // Only what a browser shows and never runs has an address here.
  await expect(page.locator('a[href^="blob:"]')).toHaveCount(1);
  await expect(link(page, 'Open the file: invented-photo.png')).toBeVisible();
  for (const name of ['invented-photo.png', 'invented-scan.tiff', 'invented-export.xml']) {
    await button(page, `I've opened it: ${name}`).press('Enter');
    await button(page, yes(sent.patient, name)).press('Enter');
    await expect(button(page, `Change: ${name}`)).toBeFocused();
  }
  await expect(page.locator('a[href^="blob:"]')).toHaveCount(0);
  await button(page, 'Send records').press('Enter');
  await expect(page.getByText(SENT)).toBeFocused();
  expect(mistakes).toEqual([]);
  await context.close();
});

// A browser shows pictures, XML and PDF files on a page of their own, unless the store says otherwise.
test('what a browser could show is saved, also under a long name', async ({ browser }, {
  project,
}) => {
  test.setTimeout(240_000);
  const label = `Saved ${project.name}`;
  const practice = newPractice(`${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
  // As long as one can be, and in both directions.
  const patient = `نورة ${'Quokkington-'.repeat(15)}`.padEnd(200, 'x');
  const sent = await newSent(browser, practice.id, staff, label, { patient });
  const visitor = await open(browser, 'light');
  await enter(visitor.page, sent);
  const names = [`invented-${'photo-'.repeat(30)}1.png`, 'invented-تصدير.xml'] as const;
  await choose(
    visitor.page,
    'Choose files',
    newFile(label, names[0], png()),
    newFile(label, names[1], xml(patient)),
  );
  await expect(visitor.page.getByText('No viruses found', { exact: true })).toHaveCount(2, {
    timeout: 60_000,
  });
  for (const name of names) {
    const opened = button(visitor.page, `I've opened it: ${name}`);
    if (await opened.isVisible()) {
      await opened.press('Enter');
      await button(visitor.page, yes(patient, name)).press('Enter');
      // Nobody waits for the answer: it may not take the focus from what comes next.
    }
  }
  await field(visitor.page, 'Your name').fill('Priya Invented');
  await visitor.page.getByRole('radio', { name: 'Full record' }).press('Space');
  await button(visitor.page, 'Send records').press('Enter');
  await received(visitor.page, practice.id);
  await visitor.context.close();

  const { context, page, mistakes } = await open(browser, 'dark');
  await signInAs(context, staff);
  context.on('request', (request) => {
    if (request.url().startsWith(RECORDS)) {
      secret(new URL(request.url()).searchParams.get('X-Amz-Signature') ?? '');
    }
  });
  await page.goto(`${STAFF}/requests/${sent.request}`);
  const record = recordOn(page);
  await expect(filesOn(record)).toHaveCount(2);
  await expectNarrow(page);
  for (const name of names) {
    const one = filesOn(record).filter({ hasText: name });
    const saving = page.waitForEvent('download');
    await one.getByRole('button').press('Enter');
    const saved = await saving;
    const kind = name.split('.').at(-1) ?? '';
    expect(saved.suggestedFilename()).toMatch(new RegExp(`^${sent.reference}-[12]\\.${kind}$`));
    expect(sumOf(await saved.path())).toBe(sumOf(chosen(label, name)));
    await expect(one.getByText(/^First downloaded on /)).toBeVisible();
  }
  // Nothing was shown, neither here nor on a page of its own.
  expect(page.url()).toBe(`${STAFF}/requests/${sent.request}`);
  expect(context.pages()).toHaveLength(1);
  await expectNarrow(page);
  expect(mistakes).toEqual([]);
  await context.close();
});

const yes = (patient: string, file: string) => `Yes, it's ${patient}'s: ${file}`;
const no = (file: string) => `No, it's someone else's: ${file}`;

/** The two answers weigh the same: nothing but their words tells them apart. */
const expectAlike = (page: Page, patient: string, file: string) =>
  expectSameLooks(button(page, yes(patient, file)), button(page, no(file)));

async function expectSameLooks(...both: Locator[]) {
  const looks = await Promise.all(
    both.map(async (one) => ({
      box: await one.boundingBox(),
      style: await one.evaluate((element) => {
        const { color, backgroundColor, borderColor, fontSize, fontWeight } =
          getComputedStyle(element);
        return { color, backgroundColor, borderColor, fontSize, fontWeight };
      }),
    })),
  );
  const [first, second] = looks;
  expect(first?.style).toEqual(second?.style);
  expect(first?.box?.width).toBeCloseTo(second?.box?.width ?? 0, 0);
  expect(first?.box?.height).toBeCloseTo(second?.box?.height ?? 0, 0);
}

for (const mode of MODES) {
  test(`somebody says whose a file is with the keyboard in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const label = `Whose ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label);
    const title = `The records of ${sent.patient}`;
    const question = `Is this ${sent.patient}, born 23 April 1961?`;
    const { context, page, mistakes } = await open(browser, mode);
    const desk = await open(browser, mode);
    await signInAs(desk.context, staff);
    await enter(page, sent);
    const rows = () =>
      fromDatabase(
        `SELECT string_agg(compared || ' ' || name, ', ' ORDER BY said_at) FROM
          transfers.file_confirmation WHERE practice_id = '${practice.id}'`,
      );
    const group = page.getByRole('group', { name: question });
    const last = 'No files left. Nothing was sent.';
    const another = (name: string) => button(page, `Choose another file: ${name}`);

    await test.step('a file that we cannot read is opened first', async () => {
      await choose(page, 'Choose files', newFile(label, 'invented-photo.png', png()));
      await expect(page.getByText('Please check this file yourself', { exact: true })).toBeVisible({
        timeout: 60_000,
      });
      await expect(group).toHaveCount(0);
      await expectScreen(page, title, mode);
      const opening = link(page, 'Open the file: invented-photo.png');
      const shown = context.waitForEvent('page');
      await opening.press('Enter');
      const tab = await shown;
      // Each browser asks for the picture in its own way, and none sends anything anywhere.
      await expect.poll(() => tab.url()).toMatch(/^blob:/);
      // The address can be there before the file is.
      await tab.waitForLoadState();
      expect(await tab.evaluate(() => document.contentType)).toBe('image/png');
      await expect
        .poll(() => tab.evaluate(() => document.querySelector('img')?.naturalWidth))
        .toBe(1);
      await tab.close();
      await expect(group).toBeFocused();
      await expectAlike(page, sent.patient, 'invented-photo.png');
      await expectScreen(page, title, mode);
    });

    await test.step("it is someone else's, and nothing is left", async () => {
      await tabTo(page, button(page, yes(sent.patient, 'invented-photo.png')));
      await tabTo(page, button(page, no('invented-photo.png')));
      await page.keyboard.press('Enter');
      await expect(page.getByRole('heading', { name: last })).toBeFocused();
      await expect(
        page.getByText(`Search your system for ${sent.patient}, born 23 April 1961.`),
      ).toBeVisible();
      await expectScreen(page, title, mode);
      // Loaded again, it says the same.
      await page.reload();
      await expect(page.getByRole('heading', { name: last })).toBeVisible();
      await button(page, 'Not a patient here').press('Enter');
      await expectHeading(page, `Tell ${practice.name} that ${sent.patient} isn't your patient?`);
      await button(page, 'Go back').press('Enter');
      await button(page, 'Go back').press('Enter');
      await expectHeading(page, title);
    });

    await test.step('the right ones are chosen', async () => {
      await choose(
        page,
        'Choose another file',
        newFile(label, 'invented-good.pdf', pdf('', aboutPatient(sent.patient))),
        newFile(label, 'invented-scan.pdf', pdf()),
        newFile(label, 'invented-wrong.pdf', pdf('wrong')),
      );
      await expect(page.getByText(last)).toHaveCount(0);
      await expect(page.getByText('Please check this file yourself', { exact: true })).toHaveCount(
        2,
        { timeout: 60_000 },
      );
      await button(page, "I've opened it: invented-wrong.pdf").press('Enter');
      await button(page, no('invented-wrong.pdf')).press('Enter');
      await expect(another('invented-wrong.pdf')).toBeFocused();
      await expect(page.getByText('Removed. Nothing was sent.')).toBeVisible();
      await expectScreen(page, title, mode);
      await button(page, 'Continue without it: invented-wrong.pdf').press('Enter');
      await expect(another('invented-wrong.pdf')).toHaveCount(0);
      await expect(page.getByText('This record is incomplete')).toHaveCount(0);
    });

    await test.step('a yes can be changed, and is said with a name', async () => {
      // This page was loaded after the first file, and has this one.
      await expect(link(page, 'Open the file: invented-scan.pdf')).toBeVisible();
      await button(page, "I've opened it: invented-scan.pdf").press('Enter');
      await button(page, yes(sent.patient, 'invented-scan.pdf')).press('Enter');
      const change = button(page, 'Change: invented-scan.pdf');
      await expect(change).toBeFocused();
      await change.press('Enter');
      await expect(group).toBeFocused();
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText('Answer the question above.')).toBeVisible();
      await expectAccessible(page);
      await button(page, yes(sent.patient, 'invented-scan.pdf')).press('Enter');
      await expect(
        page.getByText(
          `You're also saying that this file is ${sent.patient}'s: invented-scan.pdf. ${practice.name} sees your name with this.`,
        ),
      ).toBeVisible();
      await expectScreen(page, title, mode);
      holdRelease(practice.id);
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      expect(rows()).toBe('NOT_READABLE Priya Invented');
    });

    /** As if its check had ended only now. Here it can't be told when to answer. */
    const askNow = async () => {
      inDatabase(
        "UPDATE core.incoming_file SET state = 'NEEDS_CONFIRMATION', asked_at = now()" +
          ` WHERE practice_id = '${practice.id}' AND name = 'invented-scan.pdf' AND state = 'CLEARED'`,
      );
      await page.reload();
      await expect(
        page.getByText(`We need you to look at 1 file before ${practice.name} can get your files.`),
      ).toBeVisible();
    };

    await test.step('a question after Send needs a name, too', async () => {
      await askNow();
      await expect(page.getByText(SENT)).toHaveCount(0);
      await expect(
        page.getByText('Open invented-scan.pdf on your computer and check whose it is.'),
      ).toBeVisible();
      await button(page, "I've opened it: invented-scan.pdf").press('Enter');
      await expect(group).toBeFocused();
      await expectScreen(page, title, mode);
      await button(page, yes(sent.patient, 'invented-scan.pdf')).press('Enter');
      await expect(page.getByText('Type your name.')).toBeVisible();
      await field(page, 'Your name').fill('Casey Invented');
      await button(page, yes(sent.patient, 'invented-scan.pdf')).press('Enter');
      await expect(page.getByText(SENT)).toBeVisible();
      expect(rows()).toBe('NOT_READABLE Priya Invented, NOT_READABLE Casey Invented');
      await desk.page.goto(`${STAFF}/requests/${sent.request}`);
      for (const name of ['Priya', 'Casey']) {
        await expect(
          desk.page.getByText(
            `${name} Invented at ${sent.oldPractice} said that 1 file is ${sent.patient}'s.`,
          ),
        ).toBeVisible();
      }
      await expect(desk.page.getByText('invented-')).toHaveCount(0);
      await expectScreen(desk.page, 'Request', mode);
    });

    await test.step('the sending is cancelled, and the files stay', async () => {
      const cancel = button(page, 'Cancel sending');
      await cancel.press('Enter');
      const dialog = page.getByRole('dialog', { name: 'Cancel sending' });
      await expect(dialog).toContainText('The files stay here for 24 hours');
      await expectAccessible(page);
      await page.keyboard.press('Escape');
      await expect(dialog).toHaveCount(0);
      await expect(cancel).toBeFocused();
      await cancel.press('Enter');
      await dialog.getByRole('button', { name: 'Cancel sending' }).press('Enter');
      await expect(button(page, 'Change: invented-scan.pdf')).toBeVisible();
      await expectScreen(page, title, mode);
      await desk.page.reload();
      await expect(
        desk.page.getByText('The Old Practice stopped its sending and took its files back.'),
      ).toBeVisible();
      await expectScreen(desk.page, 'Request', mode);
    });

    await test.step("after Send, one is someone else's, and the others go on", async () => {
      await field(page, 'Your name').fill('Priya Invented');
      await page.getByRole('radio', { name: 'Full record' }).press('Space');
      holdRelease(practice.id);
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      const remove = button(page, 'Remove invented-scan.pdf');
      await remove.press('Enter');
      const dialog = page.getByRole('dialog', { name: 'Remove invented-scan.pdf?' });
      await expect(dialog).toContainText(`${practice.name} won't get it.`);
      await expectAccessible(page);
      await page.keyboard.press('Escape');
      await expect(dialog).toHaveCount(0);
      await expect(remove).toBeFocused();
      await askNow();
      await button(page, "I've opened it: invented-scan.pdf").press('Enter');
      await button(page, no('invented-scan.pdf')).press('Enter');
      await expect(
        page.getByText(`We've deleted invented-scan.pdf. ${practice.name} doesn't get it.`),
      ).toBeVisible();
      await expectScreen(page, title, mode);
      await button(page, 'Send the others').press('Enter');
      await expect(page.getByText(SENT)).toBeVisible();
      await expect(page.getByText('invented-scan.pdf')).toHaveCount(0);
      await expect(page.getByText('This record is incomplete')).toHaveCount(0);
    });
    expect(mistakes).toEqual([]);
    expect(desk.mistakes).toEqual([]);
    await context.close();
    await desk.context.close();
  });
}

test('what is opened is shown, and never runs', async ({ browser, browserName, playwright }, {
  project,
}) => {
  test.setTimeout(180_000);
  const label = `Shown ${project.name}`;
  const practice = newPractice(`${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
  const sent = await newSent(browser, practice.id, staff, label);
  // Without these, Playwright's browsers keep a PDF as a download, which no browser of a person does.
  const own = await playwright[browserName].launch({
    ...(browserName === 'chromium' && { channel: 'chromium' }),
    ...(browserName === 'firefox' && { firefoxUserPrefs: { 'pdfjs.disabled': false } }),
  });
  try {
    const { context, page, mistakes } = await open(own, 'light');
    await enter(page, sent);
    // The server refuses a page that says it is a picture. Here it asks about it, as if it had passed.
    await page.route('**/files', async (route) => {
      const response = await route.fetch();
      const list = (await response.json()) as { files: object[]; refused: { why: string }[] };
      const asked = list.refused
        .filter(({ why }) => why === 'WRONG_KIND')
        .map((one) => ({
          ...{ ...one, modified: 1, partSize: 1, begun: [], late: false },
          ...{ state: 'QUESTION', compared: 'NOT_READABLE' },
        }));
      await route.fulfill({
        response,
        json: { ...list, files: [...list.files, ...asked], refused: [] },
      });
    });
    await choose(
      page,
      'Choose files',
      newFile(label, 'invented-scan.pdf', pdf('', 'Invented line of a letter')),
      newFile(
        label,
        'invented-page.png',
        '<!DOCTYPE html><script>localStorage.setItem("ran", "yes")</script><p>A page</p>',
      ),
    );
    const show = async (name: string) => {
      const opening = link(page, `Open the file: ${name}`);
      await expect(opening).toBeVisible({ timeout: 60_000 });
      const shown = context.waitForEvent('page');
      await opening.press('Enter');
      const tab = await shown;
      await expect.poll(() => tab.url()).toMatch(/^blob:/);
      // The address can be there before the file is.
      await tab.waitForLoadState();
      return tab;
    };
    if (browserName === 'webkit' && process.platform === 'linux') {
      // This WebKit has no viewer for a PDF, and keeps it. Safari has one, as on a Mac.
      const kept: string[] = [];
      // The new tab never gets a page of its own, so this is said on the page that opened it.
      page.on('download', (one) => kept.push(one.url()));
      const opening = link(page, 'Open the file: invented-scan.pdf');
      await expect(opening).toBeVisible({ timeout: 60_000 });
      await opening.press('Enter');
      await expect.poll(() => kept).toEqual([expect.stringMatching(/^blob:/)]);
    } else {
      const letter = await show('invented-scan.pdf');
      // Firefox draws it into the page, WebKit has it in an element, and Chromium in frames of its viewer.
      await expect
        .poll(async () =>
          letter.frames().some((frame) => frame.url().startsWith('chrome-extension://'))
            ? 'viewer'
            : letter.evaluate(
                () =>
                  document.querySelector('.textLayer')?.textContent ??
                  document.querySelector('embed')?.type ??
                  '',
              ),
        )
        .toMatch(/^(Invented line of a letter|application\/pdf|viewer)$/);
      await letter.close();
    }
    const picture = await show('invented-page.png');
    expect(await picture.evaluate(() => document.contentType)).toBe('image/png');
    await expect(picture.getByText('A page')).toHaveCount(0);
    expect(await page.evaluate(() => localStorage.getItem('ran'))).toBeNull();
    expect(mistakes).toEqual([]);
  } finally {
    await own.close();
  }
});

for (const [what, patient] of [
  ['of 200 letters', `Wilhelmina ${'Quokkington-'.repeat(15)}Invented`.padEnd(200, 'x')],
  ['from right to left', 'نورة المخترعة'],
] as const) {
  test(`a name ${what} leaves the question readable on a phone`, async ({ browser }, {
    project,
  }) => {
    const label = `Name ${what} ${project.name}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, label, { patient });
    const { context, page, mistakes } = await open(browser, 'dark', {
      viewport: { width: 320, height: 568 },
    });
    await enter(page, sent);
    await choose(page, 'Choose files', newFile(label, 'invented-scan.tiff', tiff()));
    await expect(page.getByText('Please check this file yourself', { exact: true })).toBeVisible({
      timeout: 60_000,
    });
    await button(page, "I've opened it: invented-scan.tiff").press('Enter');
    await expect(
      page.getByRole('group', { name: `Is this ${patient}, born 23 April 1961?` }),
    ).toBeFocused();
    await expectAlike(page, patient, 'invented-scan.tiff');
    const isWide = () =>
      page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(await isWide()).toBeLessThanOrEqual(0);
    await expectAccessible(page);
    await button(page, yes(patient, 'invented-scan.tiff')).press('Enter');
    await expect(page.getByText(`Confirmed: this file is ${patient}'s`)).toBeVisible();
    await button(page, 'Change: invented-scan.tiff').press('Enter');
    await button(page, no('invented-scan.tiff')).press('Enter');
    await expect(
      page.getByText(`Search your system for ${patient}, born 23 April 1961.`),
    ).toBeVisible();
    expect(await isWide()).toBeLessThanOrEqual(0);
    await expectAccessible(page);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** Lets only the first part of a file through, until it is told otherwise. */
async function holdAfterFirst(context: BrowserContext) {
  const held: Route[] = [];
  let isHolding = true;
  await context.route(`${STORE}**`, async (route) => {
    const isLater = new URL(route.request().url()).searchParams.get('partNumber') !== '1';
    if (isHolding && isLater && route.request().method() === 'PUT') {
      held.push(route);
    } else {
      await route.continue();
    }
  });
  return {
    held,
    end: async () => {
      isHolding = false;
      await Promise.all(held.splice(0).map((route) => route.abort().catch(() => undefined)));
    },
  };
}

test('an upload goes on after the connection was lost, and after the page was closed', async ({
  browser,
}, { project }) => {
  test.setTimeout(240_000);
  const label = `Going on ${project.name}`;
  const practice = newPractice(`${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
  const sent = await newSent(browser, practice.id, staff, label);
  const path = newFile(label, 'invented-long-export.zip', bigZip(40, sent.patient));
  const opened = await open(browser, 'light');
  const code = await test.step('the connection is lost after the first part', async () => {
    const { context, page } = opened;
    const parts = watch(context);
    const store = await holdAfterFirst(context);
    const used = await enter(page, sent);
    const active = page.waitForResponse(/\/active$/);
    await choose(page, 'Choose files', path);
    await expect.poll(() => store.held.length).toBe(2);
    // Somebody is there. Choosing a file says that, too, so this doesn't show that a part does. That is
    // in Files.test.tsx.
    await active;
    await expect(page.getByText(/^Uploading: (4\d|[5-9]\d)%$/)).toBeVisible();
    await context.setOffline(true);
    await store.end();
    await expect(
      page.getByText("Waiting for the connection. We'll go on by ourselves."),
    ).toBeVisible();
    await expectAccessible(page);
    await context.setOffline(false);
    await arrived(page, 1);
    // The first part had arrived, so it was sent once.
    expect(parts.filter(({ number }) => number === '1')).toHaveLength(1);
    await button(page, 'Remove invented-long-export.zip').press('Enter');
    await expect(page.getByText('Drop the records here')).toBeVisible();
    // The server itself has the store remove it, and looks for that every 30 seconds.
    await expect
      .poll(
        () =>
          fromDatabase(
            `SELECT count(*) FROM core.incoming_file WHERE state = 'REMOVING'
              AND cancelled_at IS NOT NULL AND practice_id = '${practice.id}'`,
          ),
        { timeout: 90_000, intervals: [2_000] },
      )
      .toBe('1');
    return used;
  });

  await test.step('the page is closed after the first part', async () => {
    const { context, page } = opened;
    const store = await holdAfterFirst(context);
    // The page counts what it has handed over, so only the answer says that the part is there.
    const first = page.waitForResponse(
      (response) => response.request().method() === 'PUT' && response.url().startsWith(STORE),
    );
    await choose(page, 'Choose files', path);
    expect((await first).status()).toBe(200);
    await expect.poll(() => store.held.length).toBe(2);
    await expect(page.getByText(/^Uploading: (4\d|[5-9]\d)%$/)).toBeVisible();
    await context.close();
  });

  await test.step('somebody comes back with a new code and the same file', async () => {
    inDatabase('DELETE FROM core.network_try');
    const { context, page } = await open(browser, 'dark');
    const parts = watch(context);
    await page.goto(sent.link);
    await button(page, 'Send me a code').press('Enter');
    await type(page, await codeFor(sent, code));
    await expectHeading(page, OPENED);
    await expect(page.getByText(/^This file hasn't arrived whole\./)).toBeVisible();
    await expectAccessible(page);
    await choose(page, 'Add another file', path);
    await arrived(page, 1);
    expect(parts.map(({ number }) => number).sort()).toEqual(['2', '3']);
    await context.close();
  });
});
