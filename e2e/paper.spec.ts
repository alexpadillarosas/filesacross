/**
 * A form is printed, signed on paper, scanned and attached for one Old Practice, which then sees the
 * scan (Story 4.11). The stores run on this computer, and every check of the scan is a real one.
 */
import { expect, test, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { expectAccessible, setting } from './apps';
import { checkCompletely, newPerson, newPractice, newUploadLink, signInAs } from './people';
import type { Person, Practice } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, fromDatabase, inDatabase, secret, STAFF } from './steps';
import { enter, newReference, pdf, png, VISITOR, type Sent } from './uploads';

const LOOK = 'Look at the scan first.';

// The trace of a failed test is kept, and would hold signed addresses and what is in the scans.
test.use({ trace: 'off' });

interface Asked {
  request: string;
  entry: string;
  oldPractice: string;
  reference: string;
  address: string;
}

/** One form for these Old Practices, as if somebody had prepared it. Nobody has signed yet. */
function newPack(
  practice: Practice,
  by: Person,
  patient: string,
  oldPractices: string[],
  more: { previousName?: string; someoneElseSigns?: boolean } = {},
): { pack: string; asked: Asked[] } {
  const pack = randomUUID();
  const person = `(SELECT id FROM core.person WHERE email = '${by.email}')`;
  const asked = oldPractices.map((oldPractice) => ({
    ...{ request: randomUUID(), entry: randomUUID(), oldPractice, reference: newReference() },
    address: secret(`records.${randomUUID()}@old.example`),
  }));
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth, previous_name,' +
      ' patient_email, someone_else_signs, form_id, prepared_by, prepared_at)' +
      ` VALUES ('${pack}', '${practice.id}', '${secret(patient)}', '1961-04-23',` +
      ` ${more.previousName ? `'${secret(more.previousName)}'` : 'NULL'},` +
      ` '${secret(`p.${pack}@patient.example`)}', ${String(more.someoneElseSigns ?? false)},` +
      ` '${randomUUID()}', ${person}, now());` +
      asked
        .map(
          ({ request, entry, oldPractice, reference, address }) =>
            'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
            ` VALUES ('${entry}', '${oldPractice}', 'Dubbo', 'NSW',` +
            ` '02555${String(Math.random()).slice(2, 7)}', 'https://listing.example/paper', false);` +
            ' INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing,' +
            ' address, called_by, called_at, ended_at, needs_second, state)' +
            ` SELECT gen_random_uuid(), '${practice.id}', id, gen_random_uuid(), phone, listing,` +
            ` '${address}', ${person}, now(), now(), false, 'CONFIRMED'` +
            ` FROM transfers.directory_entry WHERE id = '${entry}';` +
            ` INSERT INTO transfers.directory_address (entry_id, address) VALUES ('${entry}', '${address}');` +
            ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
            ` status_since, created_at) VALUES ('${request}', '${practice.id}', '${pack}', '${entry}',` +
            ` '${reference}', 'WAITING_FOR_SIGNATURE', now(), now());`,
        )
        .join(''),
  );
  return { pack, asked };
}

/** A file on this computer. Its name must be in no log. */
function newFile(label: string, name: string, content: Buffer): string {
  const path = join('target/e2e/chosen', label.replaceAll(' ', '-'), name);
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
  secret(name);
  return path;
}

async function choose(page: Page, name: string, path: string) {
  const chooser = page.waitForEvent('filechooser');
  await button(page, name).press('Enter');
  await (await chooser).setFiles(path);
}

/** The files in the store where scans arrive, by the names that they have there. */
const inStore = () =>
  execFileSync(
    'docker',
    [
      ...['compose', '-p', setting('FILESACROSS_COMPOSE_PROJECT')],
      ...['exec', '-T', 'store', 'ls', '/store/incoming'],
    ],
    { encoding: 'utf8' },
  ).split('\n');

const sumOf = (content: Buffer) => createHash('sha256').update(content).digest('hex');

/** As somebody writes it beside a signature today. The practice is in Sydney. */
const today = () =>
  new Intl.DateTimeFormat('en-AU', {
    ...{ timeZone: 'Australia/Sydney', day: 'numeric', month: 'numeric', year: 'numeric' },
  }).format(new Date());

const sheetsOf = (page: Page) =>
  page.getByRole('article', { name: 'The form as it is printed' }).locator('section');

/** On paper nothing is cut off: on each page, all that is written ends above the foot. */
async function expectWholeOnPaper(page: Page, browserName: string) {
  await page.emulateMedia({ media: 'print' });
  const pages = await sheetsOf(page).evaluateAll((sections) =>
    sections.map((section) => {
      const blocks = [...section.querySelectorAll('[data-block]')];
      const foot = section.lastElementChild?.getBoundingClientRect();
      const around = section.getBoundingClientRect();
      return {
        blocks: blocks.length,
        room: (foot?.top ?? 0) - (blocks.at(-1)?.getBoundingClientRect().bottom ?? Infinity),
        below: around.bottom - (foot?.bottom ?? Infinity),
        beside: Math.max(0, section.scrollWidth - section.clientWidth),
      };
    }),
  );
  expect(pages.length).toBeGreaterThan(0);
  for (const one of pages) {
    expect(one.blocks).toBeGreaterThan(0);
    expect(one.room).toBeGreaterThanOrEqual(0);
    // The pages of a browser are divided into parts of a pixel.
    expect(one.below).toBeGreaterThanOrEqual(-1);
    expect(one.beside).toBe(0);
  }
  // Only Chrome can make one without a window. No page is empty, and none is divided.
  if (browserName === 'running') {
    const made = (await page.pdf({ preferCSSPageSize: true })).toString('latin1');
    expect(made.match(/\/Type\s*\/Page\b(?!s)/g)).toHaveLength(pages.length);
  }
  await page.emulateMedia({ media: null });
  return pages.length;
}

/** On a small phone nothing is wider than the screen. */
async function expectNarrow(page: Page) {
  const size = page.viewportSize();
  for (const width of [640, 320]) {
    await page.setViewportSize({ width, height: 700 });
    const whole = await page.evaluate(() => document.documentElement.scrollWidth);
    expect(whole).toBeLessThanOrEqual(width);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/** PRINT, ATTACH, BAD_FILE, NOT_CONFIRMED, DATE, MIXED and OTHER_KIND. */
for (const mode of MODES) {
  // One browser sees a PDF in light mode, and a picture in dark mode.
  const kind = mode === 'light' ? 'pdf' : 'png';
  test(`a form is signed on paper, as a ${kind}, in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Paper ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Ria ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Pam ${label}`, 'STAFF');
    const patient = `Written ${label}`;
    const names = [`Wallaroo ${label}`, `Quokka ${label}`] as const;
    const { pack, asked } = newPack(practice, staff, patient, [...names]);
    const [one, other] = asked;
    if (!one || !other) {
      throw new Error('There are two');
    }
    const content = kind === 'pdf' ? pdf() : png();
    const scan = newFile(label, `invented-signed-scan.${kind}`, content);
    const { context, page, mistakes } = await open(browser, mode);
    await signInAs(context, staff);
    const form = page.locator('main section').filter({
      has: page.getByRole('heading', { level: 2, name: 'Sign on paper' }),
    });
    /** As the pages write a name within a sentence. */
    const named = `\u2068${one.oldPractice}\u2069`;
    let version = '';
    let arrived = '';

    await test.step('each Old Practice has a form of its own to print', async () => {
      await page.goto(`${STAFF}/requests/${one.request}`);
      await expect(
        page.getByText(
          `Print the form, have it signed, and then attach a scan of it. It is only for ${named}.`,
        ),
      ).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await link(page, 'Print form').press('Enter');
      await expectScreen(page, 'Form', mode);
      await expect(
        page.getByText('There are 2 forms to sign, one for each practice.'),
      ).toBeVisible();
      const sheets = page.getByRole('article', { name: 'The form as it is printed' });
      await expect(sheets).toContainText(one.oldPractice);
      await expect(sheets).toContainText(patient);
      await expect(sheets).not.toContainText(other.oldPractice);
      const foot = await sheets
        .getByText(/^Reference /)
        .first()
        .innerText();
      version = /^Reference (\S+), version (\d+), page 1 of \d+$/.exec(foot)?.[2] ?? '';
      expect(foot).toContain(one.reference);
      expect(version).not.toBe('');
      await expectNarrow(page);
      await expectWholeOnPaper(page, project.name);
      expect(page.url()).not.toContain(patient);
      await link(page, 'Back to the Request').press('Enter');
      await expectHeading(page, 'Request');
    });

    await test.step('what is no scan is refused, and says why', async () => {
      await button(page, 'Attach signed form').press('Enter');
      await choose(page, 'Choose a file', newFile(label, 'invented-form.docx', Buffer.from('No')));
      await expect(page.getByText(/^Files of this kind can't be attached\./)).toBeVisible();
      await choose(page, 'Choose a file', newFile(label, 'invented-other.jpg', pdf()));
      await expect(
        page.getByText(/the file isn't what its name says\. Please scan it again\.$/),
      ).toBeVisible({ timeout: 60_000 });
      await expectAccessible(page);
    });

    await test.step('a scan is looked at before anybody can confirm it', async () => {
      await choose(page, 'Choose another file', scan);
      await expect(page.getByText(LOOK)).toBeVisible({ timeout: 60_000 });
      await expect(button(page, 'Save as the signed form')).toHaveCount(0);
      arrived = fromDatabase(
        'SELECT stored_name FROM core.incoming_file' +
          ` WHERE subject_id = '${one.request}' AND state <> 'REMOVING'`,
      );
      expect(inStore()).toContain(arrived);
      if (kind === 'pdf') {
        const coming = page.waitForEvent('download');
        await button(page, 'Save and open the PDF').press('Enter');
        const saved = await coming;
        expect(saved.suggestedFilename()).toBe(`${one.reference}-form.pdf`);
        expect(sumOf(readFileSync(await saved.path()))).toBe(sumOf(content));
      } else {
        await button(page, 'Show the scan').press('Enter');
        await expectDrawn(page);
      }
      await expect(button(page, 'Save as the signed form')).toBeVisible();
      await expect(field(page, 'Version on the paper')).toHaveValue('');
      await expect(field(page, 'Date beside the signature')).toHaveValue('');
      await expect(page.getByRole('checkbox', { checked: true })).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await expectNarrow(page);
    });

    await test.step('what is missing is said, and the first field has the focus', async () => {
      await button(page, 'Save as the signed form').press('Enter');
      await expect(field(page, 'Version on the paper')).toBeFocused();
      for (const words of [
        'Type the number of the version, such as 1.',
        'Tick this only if you can read everything. Otherwise scan the form again.',
        'Tick this only if there is a signature. Otherwise have the form signed.',
      ]) {
        await expect(page.getByText(words)).toBeVisible();
      }
      await field(page, 'Version on the paper').fill(version);
      await field(page, 'Date beside the signature').fill('1/1/2020');
      for (const tick of ['I can read everything', 'It is signed', `It is the form for ${named}`]) {
        await page.getByRole('checkbox', { name: tick }).press('Space');
      }
      await button(page, 'Save as the signed form').press('Enter');
      await expect(page.getByText(/^This version was printed only after that day\./)).toBeVisible();
      await expect(field(page, 'Date beside the signature')).toBeFocused();
      await expectAccessible(page);
    });

    await test.step('it is saved for this Old Practice only', async () => {
      await field(page, 'Date beside the signature').fill(today());
      await button(page, 'Save as the signed form').press('Enter');
      const news = page.getByText(new RegExp(`^The signed form for ${named} is saved\\.`));
      await expect(news).toBeFocused();
      await expect(news).toContainText('To sign for the others on a screen, show a new code');
      await expect(page.getByText('Ready to send', { exact: true }).first()).toBeVisible();
      await expect(page.getByText(new RegExp(`^Signed on paper on .*${staff.name}`))).toBeVisible();
      await expect(
        page.getByText(`The scan of version ${version} was confirmed as the signed form.`),
      ).toBeVisible();
      await expect(form).toHaveCount(0);
      await expect(button(page, 'Delete this scan')).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await page.goto(`${STAFF}/requests/${other.request}`);
      await expect(page.getByText('Waiting for signature', { exact: true }).first()).toBeVisible();
      await expect(form).toBeVisible();
      await expectAccessible(page);
      expect(
        await page.evaluate(() => JSON.stringify([localStorage, sessionStorage, history.state])),
      ).not.toContain(patient);
    });
    expect(mistakes).toEqual([]);
    await context.close();

    await test.step('it is gone from where it arrived', async () => {
      // The server looks for that every 30 seconds.
      await expect.poll(inStore, { timeout: 90_000, intervals: [2_000] }).not.toContain(arrived);
    });

    await test.step('the Old Practice sees it, and no hint at another one', async () => {
      inDatabase(
        'UPDATE transfers.request r SET sent_to = a.address, sent_mark = a.mark' +
          ` FROM transfers.directory_address a WHERE a.entry_id = r.entry_id AND r.id = '${one.request}';` +
          ` UPDATE transfers.request SET status = 'SENT' WHERE id = '${one.request}'`,
      );
      const { grant, token } = newUploadLink(practice.id, one.request, staff.email);
      const sent: Sent = {
        ...{ request: one.request, patient, oldPractice: one.oldPractice, address: one.address },
        ...{ grant, reference: one.reference, pack, link: `${VISITOR}/upload#${token}` },
      };
      const visitor = await open(browser, mode);
      const there = visitor.page;
      await enter(there, sent);
      await expect(there.getByRole('heading', { name: 'Signed on paper' })).toBeVisible();
      await expect(
        there.getByText(new RegExp(`^${practice.name} says: signed on paper by ${patient} on `)),
      ).toBeVisible();
      await expect(there.getByRole('main')).not.toContainText(other.oldPractice);
      const coming = there.waitForEvent('download');
      if (kind === 'pdf') {
        await button(there, 'Save the signed form').press('Enter');
      } else {
        await button(there, 'Show the signed form').press('Enter');
        await expectDrawn(there);
        await there.getByRole('button', { name: 'Larger' }).press('Enter');
        await expect(there.getByRole('button', { name: 'Larger', pressed: true })).toBeVisible();
        await button(there, 'Turn').press('Enter');
        await expectDrawn(there);
        await button(there, 'Save').press('Enter');
      }
      const saved = await coming;
      expect(saved.suggestedFilename()).toBe(`${one.reference}-form.${kind}`);
      expect(sumOf(readFileSync(await saved.path()))).toBe(sumOf(content));
      await expect(there.getByText(/^Your browser has the signed form\./)).toBeVisible();
      await expectScreen(there, `The records of ${patient}`, mode);
      await expectNarrow(there);
      expect(visitor.mistakes).toEqual([]);
      await visitor.context.close();
    });
  });

  /** PRINT, with the longest names and with the widest letters, and somebody else who signs. */
  test(`the longest form on paper is complete in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(150_000);
    const label = `${project.name} ${mode}`;
    const long = (start: string, more: string, length: number) =>
      `${start} `.padEnd(length, more).trimEnd().padEnd(length, 'W');
    const contents = [
      { words: 'and the Invented Hills ', length: 200, someoneElseSigns: true },
      { words: 'WMWMWMWMWMWM ', length: 200, someoneElseSigns: false },
    ];
    for (const [index, { words, length, someoneElseSigns }] of contents.entries()) {
      const which = `${label} ${String(index)}`;
      const practice = newPractice(long(`Printing ${which}`, words, length));
      checkCompletely(practice, newPerson(practice, `Ola ${which}`, 'PRACTICE_ADMIN'));
      const staff = newPerson(practice, `Stu ${which}`, 'STAFF');
      const oldPractice = long(`Numbat ${which}`, words, length);
      const { asked } = newPack(
        practice,
        staff,
        long(`Long ${which}`, words, length),
        [oldPractice],
        {
          previousName: long(`Before ${which}`, words, length),
          someoneElseSigns,
        },
      );
      const { context, page, mistakes } = await open(browser, mode);
      await signInAs(context, staff);
      await page.goto(`${STAFF}/requests/${asked[0]?.request ?? ''}/form`);
      await expect(sheetsOf(page).first()).toContainText(practice.name);
      await expect(page.getByText(/^There are \d+ forms to sign/)).toHaveCount(0);
      const pages = await expectWholeOnPaper(page, project.name);
      await expect(sheetsOf(page).last()).toContainText(
        `page ${String(pages)} of ${String(pages)}`,
      );
      await expectScreen(page, 'Form', mode);
      await expectNarrow(page);
      expect(mistakes).toEqual([]);
      await context.close();
    }
  });
}

/** The picture is seen: one grey point, as large as its place. */
async function expectDrawn(page: Page) {
  const picture = page.getByRole('img', { name: 'Scan of the signed form' });
  await expect(picture).toBeVisible();
  await expect
    .poll(() =>
      picture.evaluate((canvas) => [
        ...((canvas as HTMLCanvasElement).getContext('2d')?.getImageData(0, 0, 1, 1).data ?? []),
      ]),
    )
    .toEqual([128, 128, 128, 255]);
}
