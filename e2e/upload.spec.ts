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
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, fromDatabase, inDatabase, secret, STAFF } from './steps';
import { codeFor, enter, newSent, OPENED, pdf, png, tiff, type, zip } from './uploads';

const STORE = 'https://127.0.0.1:24333/incoming/';
const MB = 1024 * 1024;
const SENT = "Your files were sent, and we're checking them. You can close this page.";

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

/** With content that can't be made smaller, and a little below the size, so that the parts are full. */
const bigZip = (megabytes: number) => zip('invented.pdf', pdf(randomBytes(megabytes * MB - 1024)));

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
        newFile(label, 'invented-export-of-everything.zip', bigZip(17)),
        newFile(label, 'invented-letters.PDF', pdf()),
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
        [dropped, pdf().toString('latin1')] as const,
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
    const refused = () =>
      fromDatabase(
        `SELECT count(*) || ' ' || count(left_out_at) FROM core.refused_file
          WHERE practice_id = '${practice.id}'`,
      );

    await test.step('each file gets its result by itself', async () => {
      await choose(
        page,
        'Choose files',
        newFile(label, 'invented-good.pdf', pdf()),
        newFile(label, 'invented-virus.pdf', pdf(virus())),
        newFile(label, 'invented-locked.zip', zip('a.pdf', pdf(), { hasPassword: true })),
        newFile(label, 'invented-program.zip', zip(secret('invented-tool.exe'), Buffer.from('MZ'))),
      );
      for (const words of [
        'No viruses found',
        'Not accepted: we found a virus',
        'Not accepted: this ZIP has a password',
        "Not accepted: we don't take this kind of file",
        'The problem is in "invented-tool.exe". Take it out of the ZIP, then add the ZIP again.',
      ]) {
        await expect(page.getByText(words, { exact: true })).toBeVisible({ timeout: 60_000 });
      }
      expect(refused()).toBe('3 0');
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
      for (const name of ['invented-virus.pdf', 'invented-program.zip']) {
        await choose(
          page,
          `Choose another file: ${name}`,
          newFile(label, `better-${name}`, name.endsWith('.zip') ? zip('a.pdf', pdf()) : pdf()),
        );
        await expect(button(page, `Choose another file: ${name}`)).toHaveCount(0);
      }
      await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(3, {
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
      await button(page, 'Send records').press('Enter');
      await expect(page.getByText(SENT)).toBeFocused();
      await expect(page.getByText('No viruses found', { exact: true })).toHaveCount(3);
      const left = page.getByText('invented-locked.zip was left out.');
      await expect(left).toContainText('Not accepted: this ZIP has a password');
      await expect(left).toContainText(practice.name);
      await expect(page.getByText('This record is incomplete')).toBeVisible();
      await expectScreen(page, title, mode);
    });
    expect(mistakes).toEqual([]);
    await context.close();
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
    const passed = (files: number) =>
      expect(page.getByText('No viruses found', { exact: true })).toHaveCount(files, {
        timeout: 60_000,
      });
    const send = async () => {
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
        newFile(label, 'invented-first.pdf', pdf()),
        newFile(label, 'invented-second.pdf', pdf('second')),
        newFile(label, 'invented-third.pdf', pdf('the third')),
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
        newFile(label, 'invented-better.pdf', pdf('better')),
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
    newFile(label, 'invented-fine.pdf', pdf()),
    newFile(label, 'invented-export.zip', zip('a.pdf', pdf(virus()))),
  );
  await arrived(page, 2);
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

test('pictures and an export pass every check', async ({ browser }, { project }) => {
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
  await field(page, 'Your name').fill('Priya Invented');
  await page.getByRole('radio', { name: 'Full record' }).press('Space');
  await button(page, 'Send records').press('Enter');
  await expect(page.getByText(SENT)).toBeVisible();
  expect(mistakes).toEqual([]);
  await context.close();
});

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
  const path = newFile(label, 'invented-long-export.zip', bigZip(40));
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
