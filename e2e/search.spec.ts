/** Searching and filtering the Requests of the practice (Story 5.8). */
import { expect, type Page } from '@playwright/test';
import { randomInt, randomUUID } from 'node:crypto';
import { expectAccessible } from './apps';
import {
  newOldPractice,
  newPerson,
  newPractice,
  signInAs,
  type Person,
  type Practice,
} from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';
import { test } from './test';

const SEARCH = 'Search your Requests';
const CLEAR = 'Clear search and filters';

/** One Request in any status, without the rules for the next status, which the server tests look at. */
function newRequest(
  { id: practice }: Practice,
  { email }: Person,
  entry: string,
  patient: string,
  status = 'WAITING_FOR_SIGNATURE',
) {
  const [pack, request] = [randomUUID(), randomUUID()];
  const letters = '2345679CDFGHJKMNPQRTVWXY';
  const six = Array.from({ length: 6 }, () => letters[randomInt(letters.length)]).join('');
  const reference = `${six.slice(0, 3)}-${six.slice(3)}`;
  inDatabase(
    'SET session_replication_role = replica;' +
      ' INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,' +
      ' patient_email, someone_else_signs, form_id, prepared_by, prepared_at)' +
      ` SELECT '${pack}', '${practice}', '${secret(patient)}', '1961-04-23',` +
      ` '${secret(`patient.${pack}@patient.example`)}', false, '${randomUUID()}', id, now()` +
      ` FROM core.person WHERE email = '${email}';` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at, closed_reason) VALUES ('${request}', '${practice}', '${pack}', '${entry}',` +
      ` '${reference}', '${status}', now(), now(),` +
      ` ${status === 'CLOSED' ? "'WITHDRAWN'" : 'NULL'})`,
  );
  return { id: request, reference };
}

const box = (page: Page) => field(page, SEARCH);
const rows = (page: Page) => page.getByRole('listitem');
const patientsOn = (page: Page) => rows(page).getByRole('link').allInnerTexts();

/** A practice with somebody signed in, and an Old Practice that is like no name of other tests. */
function begin(what: string, projectName: string, phone: string) {
  const practice = newPractice(`${what} ${projectName} Clinic`);
  const staff = newPerson(practice, `Sela ${what} ${projectName}`, 'STAFF');
  const admin = newPerson(practice, `Odo ${what} ${projectName}`, 'PRACTICE_ADMIN');
  const entry = newOldPractice(practice, admin, `Wambenger ${what} ${projectName}`, phone);
  return { practice, staff, entry };
}
const placeOf = (projectName: string) => ['running', 'firefox', 'webkit'].indexOf(projectName);

for (const mode of MODES) {
  test(`a Request is found by a part of a name or its Reference in ${mode}`, async ({ browser }, {
    project,
  }) => {
    const place = placeOf(project.name) * 2 + MODES.indexOf(mode);
    const { context, page, mistakes } = await open(browser, mode);
    const { practice, staff, entry } = begin(
      `Seeks ${mode}`,
      project.name,
      `025550664${String(place)}`,
    );
    const wanted = 'Zoë Thistlewood-Marn';
    const similar = 'Ana Thistlewoot';
    const { reference } = newRequest(practice, staff, entry, wanted, 'COMPLETE');
    newRequest(practice, staff, entry, similar);
    newRequest(practice, staff, entry, 'Bo Quillfeather');
    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests`);
    await expect(rows(page)).toHaveCount(2);

    await box(page).fill(secret('thistlewood'));
    await expect(page.getByText('2 Requests were found.')).toBeVisible();
    expect(await patientsOn(page)).toEqual([wanted, similar]);
    await expect(rows(page).first().getByText('Finished', { exact: true })).toBeVisible();
    await expect(rows(page).last().getByText('Similar name', { exact: true })).toBeVisible();
    await expect(box(page)).toBeFocused();
    await expectScreen(page, 'All requests', mode);

    await box(page).fill(reference.toLowerCase().replace('-', ''));
    await expect(page.getByText('1 Request was found.')).toBeVisible();
    expect(await patientsOn(page)).toEqual([wanted]);

    await box(page).fill(secret('nobody of that name'));
    await expect(page.getByText('No Request was found.')).toBeVisible();
    await expect(rows(page)).toHaveCount(0);
    await expectAccessible(page);

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

for (const mode of MODES) {
  test(`the statuses are filters that stay visible in ${mode}`, async ({ browser }, {
    project,
  }) => {
    const place = placeOf(project.name) * 2 + MODES.indexOf(mode);
    const { context, page, mistakes } = await open(browser, mode);
    const { practice, staff, entry } = begin(
      `Sifts ${mode}`,
      project.name,
      `025550665${String(place)}`,
    );
    newRequest(practice, staff, entry, 'Ivo Closedman', 'CLOSED');
    newRequest(practice, staff, entry, 'Una Waitingham');
    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests`);
    await expect(rows(page)).toHaveCount(1);

    // With the keyboard only.
    await page.locator('summary').press('Enter');
    await page.getByRole('checkbox', { name: 'Closed', exact: true }).press('Space');
    await expect(page.getByText('1 Request was found.')).toBeVisible();
    expect(await patientsOn(page)).toEqual(['Ivo Closedman']);
    await expectScreen(page, 'All requests', mode);
    await page.locator('summary').press('Enter');
    await expect(page.getByText('Only with this status: Closed')).toBeVisible();
    for (const width of [640, 375, 320]) {
      await page.setViewportSize({ width, height: 700 });
      const whole = await page.evaluate(() => document.documentElement.scrollWidth);
      expect(whole).toBeLessThanOrEqual(width);
      await expectAccessible(page);
    }

    // With words, both must fit.
    await box(page).fill(secret('waitingham'));
    await expect(page.getByText('No Request was found.')).toBeVisible();
    await box(page).fill(secret('closedman'));
    await expect(page.getByText('1 Request was found.')).toBeVisible();
    expect(await patientsOn(page)).toEqual(['Ivo Closedman']);

    await button(page, CLEAR).press('Enter');
    await expect(box(page)).toBeFocused();
    await expect(button(page, CLEAR)).toHaveCount(0);
    await expect(link(page, 'Una Waitingham')).toBeVisible();

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

for (const mode of MODES) {
  test(`the typed words hide with the names in ${mode}`, async ({ browser }, { project }) => {
    const place = placeOf(project.name) * 2 + MODES.indexOf(mode);
    const { context, page, mistakes } = await open(browser, mode);
    const { practice, staff, entry } = begin(
      `Veils ${mode}`,
      project.name,
      `025550667${String(place)}`,
    );
    const { reference } = newRequest(practice, staff, entry, 'Ada Nightshadewell');
    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests`);
    const typed = secret('nightshadewell');
    await box(page).fill(typed);
    await expect(link(page, 'Ada Nightshadewell')).toBeVisible();

    const expectHidden = async () => {
      await expect(page.getByText('The words you typed are hidden.')).toBeVisible();
      await expect(box(page)).toHaveValue('');
      await expect(link(page, reference)).toBeVisible();
      const whole = await page.evaluate(
        () =>
          document.documentElement.outerHTML +
          [...document.querySelectorAll('input')].map(({ value }) => value).join(' '),
      );
      expect(whole.toLowerCase()).not.toContain(typed);
    };
    // By the mouse, which gives a button the keyboard only in some browsers.
    await button(page, 'Hide names').click();
    await expectHidden();
    await expectScreen(page, 'All requests', mode);
    await box(page).focus();
    await expect(box(page)).toHaveValue(typed);
    await expect(page.getByText('The words you typed are hidden.')).toHaveCount(0);

    await link(page, reference).press('Enter');
    await expectHeading(page, 'Request');
    await page.goBack();
    await expectHidden();
    await link(page, 'Map').press('Enter');
    await expectHeading(page, 'Map');
    await expectHidden();

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

test('a search is still there after a Request and on the Map, and its words nowhere else', async ({
  browser,
}, { project }) => {
  const { context, page, mistakes } = await open(browser, 'light');
  const { practice, staff, entry } = begin(
    'Returns',
    project.name,
    `025550666${String(placeOf(project.name))}`,
  );
  for (let count = 0; count < 60; count++) {
    newRequest(practice, staff, entry, `Pip${String(count)} Marrowbank`);
  }
  const typed = 'marrowbank';
  const addresses: string[] = [];
  page.on('request', (request) => addresses.push(request.url()));
  await signInAs(context, staff);
  await page.goto(`${STAFF}/requests`);
  await box(page).fill(secret(typed));
  await expect(page.getByText('60 Requests were found.')).toBeVisible();
  await button(page, 'Show more Requests').press('Enter');
  await expect(rows(page)).toHaveCount(60);
  const last = (await patientsOn(page)).at(-1) ?? '';
  await link(page, last).press('Enter');
  await expectHeading(page, 'Request');
  await page.goBack();
  await expect(rows(page)).toHaveCount(60);
  await expect(box(page)).toHaveValue(typed);
  await expect(link(page, last)).toBeFocused();
  await expect(link(page, last)).toBeInViewport();

  const stored = await page.evaluate(() =>
    JSON.stringify([
      ...[Object.entries(localStorage), Object.entries(sessionStorage)],
      ...[history.state as unknown, document.cookie, document.title, location.href],
    ]),
  );
  expect(stored.toLowerCase()).not.toContain(typed);
  expect(addresses.join('\n').toLowerCase()).not.toContain(typed);

  await link(page, 'Map').press('Enter');
  await expectHeading(page, 'Map');
  await expect(box(page)).toHaveValue(typed);
  await expect(page.getByText('60 Requests were found.')).toBeVisible();
  await expectAccessible(page);
  await button(page, CLEAR).press('Enter');
  await expect(page.locator('[data-boat]').first()).toBeVisible();

  // Loading the page again is a new beginning, because nothing was stored.
  await box(page).fill(secret(typed));
  await expect(page.getByText('60 Requests were found.')).toBeVisible();
  await page.reload();
  await expectHeading(page, 'Map');
  await expect(box(page)).toHaveValue('');

  expect(mistakes).toEqual([]);
  await context.close();
});
