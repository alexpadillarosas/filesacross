/** What this computer keeps of a palette (Story 8.1, SHARED), in every browser. */
import { expect } from '@playwright/test';
import { LAVENDER } from './apps';
import { paletteColour } from './contrast';
import { holdApp } from './firstFrame';
import { backgroundOf, newPerson, newPractice, signInAs } from './people';
import { button } from './screens';
import { expectHeading, STAFF } from './steps';
import { test } from './test';

const SEA = paletteColour('sea', 'sea', 'light');

test('a palette is kept only until the browser closes or somebody signs out in any tab', async ({
  browser,
}, { project }) => {
  const context = await browser.newContext({ colorScheme: 'light' });
  const copy = async () =>
    (await context.cookies()).find(({ name }) => name.startsWith('__Host-palette'));
  const practice = newPractice(`Invented Copy ${project.name} Clinic`);
  await signInAs(context, newPerson(practice, `Lou Copy ${project.name}`, 'STAFF'));
  const page = await context.newPage();
  await page.goto(`${STAFF}/appearance`);
  await page.getByRole('radio', { name: 'Sea', exact: true }).press('Space');
  await expect.poll(() => backgroundOf(page)).toBe(SEA);
  await expect.poll(async () => (await copy())?.value).toMatch(/^sea\.\d{13}$/);
  // -1: without an age, so the browser forgets it when it closes.
  expect(await copy()).toMatchObject({
    ...{ name: '__Host-palette', path: '/', expires: -1 },
    ...{ secure: true, httpOnly: false, sameSite: 'Strict' },
  });
  expect(await page.evaluate(() => Object.keys(localStorage))).not.toContain('palette');

  // Another tab has it before the app starts.
  const other = await context.newPage();
  const release = await holdApp(other);
  await other.goto(STAFF, { waitUntil: 'commit' });
  await expect(other.locator('body')).toHaveCSS('background-color', SEA);
  release();
  await expectHeading(other, 'Home');

  // It asks, and the answer comes only after somebody has signed out in the first tab.
  let answered = (): void => undefined;
  let answer = (): void => undefined;
  const isAnswered = new Promise<void>((resolve) => (answered = resolve));
  const mayAnswer = new Promise<void>((resolve) => (answer = resolve));
  let questions = 0;
  // Before the question waits, because the app gives it up after a few seconds.
  await page.goto(STAFF);
  await expect(button(page, 'Sign out')).toBeVisible();
  await other.route('**/api/staff/session', async (route) => {
    questions++;
    if (questions === 1) {
      const response = await route.fetch();
      expect(response.status()).toBe(200);
      answered();
      await mayAnswer;
      await route.fulfill({ response });
    }
    // No later question gets an answer, so nothing else can put it right.
  });
  await isAnswered;
  await button(page, 'Sign out').press('Enter');
  await expectHeading(page, 'Sign in');
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  expect(await copy()).toBeUndefined();
  const late = other.waitForResponse('**/api/staff/session');
  answer();
  await late;
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  await expect.poll(() => questions).toBeGreaterThan(1);
  expect(await copy()).toBeUndefined();
  await context.close();
});
