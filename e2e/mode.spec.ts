import { expect, type Page } from '@playwright/test';
import { APPS, expectAccessible, LAVENDER, setting } from './apps';
import { expectReadable } from './contrast';
import { cornerOf, film, holdApp } from './firstFrame';
import { backgroundOf, newPerson, newPractice, signInAs } from './people';
import { expectHeading, STAFF } from './steps';
import { test } from './test';

const MODES = ['light', 'dark'] as const;
const other = (mode: 'light' | 'dark') => (mode === 'light' ? 'dark' : 'light');

/** Opens the page with the choice, and makes it. */
async function choose(page: Page, name: 'System' | 'Light' | 'Dark') {
  await page.goto(`${STAFF}/appearance`);
  const saved = page.waitForResponse('**/api/staff/mode');
  await page.getByRole('radio', { name }).check();
  expect((await saved).status()).toBe(200);
}
const expectColour = (page: Page, mode: 'light' | 'dark') =>
  expect.poll(() => backgroundOf(page)).toBe(LAVENDER[mode]);

test('a choice shows at once, and goes with the person to other computers', async ({ browser }) => {
  const practice = newPractice('Invented Mode Clinic');
  const sam = newPerson(practice, 'Sam Mode', 'STAFF');
  const ash = newPerson(practice, 'Ash Mode', 'STAFF');
  const [own, shared] = await Promise.all([
    browser.newContext({ colorScheme: 'light' }),
    browser.newContext({ colorScheme: 'light' }),
  ]);
  await signInAs(own, sam);
  const page = await own.newPage();
  await page.goto(STAFF);
  await page.getByRole('link', { name: 'Colours' }).click();
  await expectHeading(page, 'Colours');

  // NEW_ACCOUNT: System, in Lavender.
  await expect(page.getByRole('radio', { name: 'System' })).toBeChecked();
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  await expectAccessible(page);

  // CHOSEN: with the keyboard, and without loading the page again.
  await page.evaluate(() => {
    window.name = 'the same page';
  });
  let loads = 0;
  page.on('load', () => loads++);
  await page.keyboard.press('Tab');
  await expect(page.getByRole('radio', { name: 'System' })).toBeFocused();
  // The arrow keys pass Light, which is saved too.
  const saved = page.waitForResponse(
    (answer) =>
      answer.url().endsWith('/api/staff/mode') &&
      (answer.request().postDataJSON() as { mode: string }).mode === 'DARK',
  );
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('ArrowDown');
  await expect(page.getByRole('radio', { name: 'Dark' })).toBeChecked();
  expect(await backgroundOf(page)).toBe(LAVENDER.dark);
  expect((await saved).status()).toBe(200);
  await expectAccessible(page);
  expect(loads).toBe(0);
  await expect
    .poll(() => page.evaluate(() => Object.entries(localStorage)))
    .toEqual([['mode', 'dark']]);

  // OTHER_COMPUTER
  await signInAs(shared, sam);
  const second = await shared.newPage();
  await second.goto(STAFF);
  await expectHeading(second, 'Home');
  await expectColour(second, 'dark');

  // SHARED_COMPUTER: nobody is known on the sign-in page, and the next person gets their own mode.
  await second.getByRole('button', { name: 'Sign out' }).click();
  await expectHeading(second, 'Sign in');
  expect(await backgroundOf(second)).toBe(LAVENDER.dark);
  await signInAs(shared, ash);
  await second.goto(`${STAFF}/appearance`);
  await expect(second.getByRole('radio', { name: 'System' })).toBeChecked();
  await expectColour(second, 'light');
  // And the first person still has the own one.
  await page.reload();
  await expect(page.getByRole('radio', { name: 'Dark' })).toBeChecked();
  expect(await backgroundOf(page)).toBe(LAVENDER.dark);
  await Promise.all([own.close(), shared.close()]);
});

test('System follows the computer while the page is open, and a chosen mode does not', async ({
  page,
  context,
}) => {
  await signInAs(context, newPerson(newPractice('Invented System Clinic'), 'Kit System', 'STAFF'));
  await page.goto(STAFF);
  await expectHeading(page, 'Home');
  for (const colorScheme of ['dark', 'light', 'dark'] as const) {
    await page.emulateMedia({ colorScheme });
    await expectColour(page, colorScheme);
  }

  await choose(page, 'Light');
  await expectColour(page, 'light');
  await page.emulateMedia({ colorScheme: 'light' });
  await choose(page, 'Dark');
  await expectColour(page, 'dark');
  // Paper is white, whatever is on the screen.
  await page.emulateMedia({ media: 'print' });
  await expectColour(page, 'light');
  await expectReadable(page);
  await page.emulateMedia({ media: 'screen' });
  await choose(page, 'System');
  await expectColour(page, 'light');
});

test('a choice that is not saved says so, and shows the stored one', async ({ page, context }) => {
  await signInAs(context, newPerson(newPractice('Invented Lost Clinic'), 'Pat Lost', 'STAFF'));
  await choose(page, 'Light');
  await page.route('**/api/staff/mode', (route) => route.abort('connectionrefused'));
  await page.getByRole('radio', { name: 'Dark' }).click();
  await expect(page.getByRole('status')).toContainText('may not be saved');
  await expect(page.getByRole('radio', { name: 'Light' })).toBeChecked();
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  await expectAccessible(page);
});

for (const mode of MODES) {
  test(`the first frame is ${mode} on a ${other(mode)} computer`, async ({ browser }) => {
    const context = await browser.newContext({ colorScheme: other(mode) });
    await signInAs(
      context,
      newPerson(newPractice(`Frame ${mode} Clinic`), `Jo Frame ${mode}`, 'STAFF'),
    );
    const page = await context.newPage();
    const reader = await browser.newPage();
    await choose(page, mode === 'light' ? 'Light' : 'Dark');
    await expect.poll(() => page.evaluate(() => localStorage.getItem('mode'))).toBe(mode);

    /** Loads the page again, and gives every colour that was on the screen meanwhile. */
    const coloursOfReload = async () => {
      const release = await holdApp(page);
      const frames = await film(page);
      await page.reload({ waitUntil: 'commit' });
      // The empty page, before our app starts.
      await expect
        .poll(async () => {
          const colour = await cornerOf(reader, await page.screenshot());
          return Object.values(LAVENDER).includes(colour);
        })
        .toBe(true);
      const before = frames.count();
      release();
      await expectHeading(page, 'Colours');
      await expectColour(page, mode);
      await expect.poll(frames.count).toBeGreaterThan(before);
      const colours = [];
      for (const frame of await frames.end()) {
        colours.push(await cornerOf(reader, frame));
      }
      return new Set(colours);
    };
    expect(await coloursOfReload()).toEqual(new Set([LAVENDER[mode]]));

    // The same without the small script has the flash. So this way of looking does notice one.
    await page.route('**/assets/firstPaint-*.js', (route) => route.abort());
    expect(await coloursOfReload()).toContain(LAVENDER[other(mode)]);
    await context.close();
    await reader.close();
  });
}

test('a visitor gets the mode of the own device, and no choice', async ({ page }) => {
  const address = setting('FILESACROSS_VISITOR_ORIGIN');
  await page.emulateMedia({ colorScheme: 'dark' });
  await page.goto(address);
  // Not even something that is kept there changes it.
  await page.evaluate(() => {
    localStorage.setItem('mode', 'light');
  });
  await page.reload();
  await expect(page.getByRole('status')).toHaveText(APPS[1]?.running ?? '?');
  expect(await backgroundOf(page)).toBe(LAVENDER.dark);
  await page.emulateMedia({ colorScheme: 'light' });
  await expectColour(page, 'light');
  for (const role of ['radio', 'link', 'combobox', 'checkbox', 'switch'] as const) {
    await expect(page.getByRole(role)).toHaveCount(0);
  }
  // Only those for a Reference.
  await expect(page.getByRole('button')).toHaveText(['Send me a code', 'I already have a code']);
});
