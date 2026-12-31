/**
 * An Old Practice uploads its files to the store and sends them (Story 4.2). The store runs on this
 * computer, and everything else is as in production: the same program signs each part, and the browser
 * sends it straight there.
 */
import { expect, test, type BrowserContext, type Page, type Route } from '@playwright/test';
import { randomBytes } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice } from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, fromDatabase, inDatabase, secret } from './steps';
import { codeFor, enter, newSent, OPENED, type } from './uploads';

const STORE = 'https://127.0.0.1:24333/incoming/';
const MB = 1024 * 1024;
const SENT = 'We have your files and are checking them. You can close this page.';

// The trace of a failed test is kept, and would hold signed addresses and what is in the files.
test.use({ trace: 'off' });

/** A file on this computer. Its name must be in no log. */
function newFile(label: string, name: string, content: Buffer | string): string {
  const folder = join('target/e2e/chosen', label.replaceAll(' ', '-'));
  mkdirSync(folder, { recursive: true });
  const path = join(folder, name);
  writeFileSync(path, content);
  secret(name);
  return path;
}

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
        newFile(label, 'invented-export-of-everything.zip', randomBytes(17 * MB)),
        newFile(label, 'invented-letters.PDF', 'Invented letters'),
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
      const dropped = secret('invented-scan.jpg');
      const data = await page.evaluateHandle((name) => {
        const transfer = new DataTransfer();
        transfer.items.add(new File(['Invented scan'], name));
        return transfer;
      }, dropped);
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
      await field(page, 'Your name').press('Enter');
      await expect(page.getByText(SENT)).toBeVisible();
      await expect(page.getByText(SENT)).toBeFocused();
      await expect(page.getByText('invented-letters.PDF')).toBeVisible();
      await expect(button(page, "I can't send this")).toHaveCount(0);
      await expectScreen(page, title, mode);
      // Loaded again, it says the same.
      await page.reload();
      await expect(page.getByText(SENT)).toBeVisible();
      await expect(button(page, 'Send records')).toHaveCount(0);
    });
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
  const path = newFile(label, 'invented-long-export.zip', randomBytes(40 * MB));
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
