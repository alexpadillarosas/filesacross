/** The nine palettes (Story 8.1). Every other screen is checked in Lavender only. */
import { expect, type Locator, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { contrast } from '../ui-tokens/src/contrast';
import { PALETTES } from '../ui-tokens/src/palettes';
import { VISIBLE } from '../ui-tokens/src/readPalettes';
import { APPS, expectAccessible, LAVENDER, setting } from './apps';
import { builtPalettes } from './builtPalettes';
import { expectReadable, hexOf, paletteColour } from './contrast';
import { coloursIn, cornerOf, holdApp } from './firstFrame';
import { backgroundOf, newPerson, newPractice, signInAs } from './people';
import { button, link, MODES } from './screens';
import { expectHeading, inDatabase, STAFF } from './steps';
import { test } from './test';

const NAMES = {
  blue: 'Clear blue',
  white: 'Clean white',
  eucalyptus: 'Eucalyptus',
  lavender: 'Lavender',
  sunset: 'Sunset',
  sea: 'Sea',
  lagoon: 'Lagoon',
  mango: 'Mango',
  flamingo: 'Flamingo',
} as const satisfies Record<(typeof PALETTES)[number], string>;
const PRACTICE = 'Same as my practice';

const radio = (page: Page, name: string) => page.getByRole('radio', { name, exact: true });
/** On the page with the choice. */
async function choose(page: Page, name: string) {
  const saved = page.waitForResponse('**/api/staff/palette');
  await radio(page, name).check();
  expect((await saved).status()).toBe(200);
}
const expectPalette = (page: Page, palette: string, mode: 'light' | 'dark' = 'light') =>
  expect.poll(() => backgroundOf(page)).toBe(paletteColour(palette, 'sea', mode));
const kept = (page: Page) =>
  page.evaluate(() => /__Host-palette=([^;]*)/.exec(document.cookie)?.[1] ?? null);

for (const mode of MODES) {
  test(`Home can be read in every palette in ${mode}`, async ({ browser }) => {
    test.setTimeout(180_000);
    const pictures = join(setting('FILESACROSS_SCREENS'), '..', 'palettes');
    mkdirSync(pictures, { recursive: true });
    const context = await browser.newContext({ colorScheme: mode });
    const practice = newPractice(`Invented Palette ${mode} Clinic`);
    await signInAs(context, newPerson(practice, `Kim Palette ${mode}`, 'PRACTICE_ADMIN'));
    // So one thing of its checklist is done, and the others are missing.
    inDatabase(`UPDATE core.practice SET phone = '0255501234' WHERE id = '${practice.id}'`);
    const [page, reader] = [await context.newPage(), await browser.newPage()];
    await page.goto(STAFF);
    const seen = new Set<string>();
    const statuses = new Set<string>();
    for (const palette of PALETTES) {
      await link(page, 'Colours').click();
      await choose(page, NAMES[palette]);
      await expectPalette(page, palette, mode);
      await expectEdges(page, reader, palette, mode);
      await link(page, 'Back to Home').click();
      await expectHeading(page, 'Home');
      await expect(page.getByText(practice.name)).toBeVisible();
      await expectAccessible(page);
      const picture = await page.screenshot({ path: join(pictures, `${palette} ${mode}.png`) });
      const corner = await cornerOf(reader, picture);
      expect(corner).toBe(paletteColour(palette, 'sea', mode));
      seen.add(corner);
      // STATUS, where its words are.
      await link(page, 'Practice settings').click();
      await expect(page.getByText('Done', { exact: true })).toBeVisible();
      await expectReadable(page);
      statuses.add(await coloursOfStatus(page));
      await link(page, 'Back to Home').click();
    }
    expect(seen.size).toBe(9);
    const colour = (role: string) => paletteColour('lavender', role, mode);
    expect([...statuses]).toEqual([
      `Missing: ${colour('need')} on ${colour('needbg')}, Done: ${colour('ok')} on ${colour('okbg')}`,
    ]);
    await context.close();
    await reader.close();
  });
}

/** The colours of the two statuses of the checklist, with their words. */
const coloursOfStatus = async (page: Page) => {
  const found: string[] = [];
  for (const words of ['Missing', 'Done']) {
    const status = page.getByRole('listitem').getByText(words, { exact: true }).first();
    found.push(
      await status.evaluate((one) => {
        const { color, backgroundColor } = getComputedStyle(one);
        return `${one.textContent}: ${color} on ${backgroundColor}`;
      }),
    );
  }
  return found.join(', ');
};

/**
 * The browser itself draws a radio button and the ring around whatever has the focus. So they are
 * measured in a picture: something in it must have 3:1 to the paper around it.
 */
async function expectEdges(page: Page, reader: Page, palette: string, mode: 'light' | 'dark') {
  const paper = hexOf(palette, 'paper', mode);
  const best = async (one: Locator, around: number, frame?: number) => {
    // In the middle, because a picture is cut off at the edge of the window.
    await one.evaluate((element) => {
      element.scrollIntoView({ block: 'center' });
    });
    const box = await one.boundingBox();
    const height = page.viewportSize()?.height ?? 0;
    if (!box || box.y < around || box.y + box.height + around > height) {
      throw new Error('It is not completely on the screen');
    }
    const clip = {
      ...{ x: box.x - around, y: box.y - around },
      ...{ width: box.width + 2 * around, height: box.height + 2 * around },
    };
    const colours = await coloursIn(reader, await page.screenshot({ clip }), frame);
    return Math.max(...colours.map((colour) => contrast(colour, paper)));
  };
  const chosen = page.getByRole('radio', {
    name: NAMES[palette as keyof typeof NAMES],
    exact: true,
  });
  const what = `${palette}, ${mode}`;
  // Without the focus, so that no ring is taken for the edge.
  await page.evaluate(() => {
    (document.activeElement as HTMLElement | null)?.blur();
  });
  expect(await best(radio(page, PRACTICE), 0), `free, ${what}`).toBeGreaterThanOrEqual(VISIBLE);
  expect(await best(chosen, 0), `chosen, ${what}`).toBeGreaterThanOrEqual(VISIBLE);
  // One pixel is left out, because it can stand between two.
  expect(await best(chosen, 5, 4), `nothing around it, ${what}`).toBeLessThan(1.05);
  await link(page, 'Back to Home').focus();
  await page.keyboard.press('Shift+Tab');
  await expect(chosen).toBeFocused();
  expect(await best(chosen, 5, 4), `focus, ${what}`).toBeGreaterThanOrEqual(VISIBLE);
}

/** CHOOSE: each picture has the colours of its own palette, whatever the page has. */
for (const mode of MODES) {
  test(`the small pictures show their own palettes in ${mode}`, async ({ browser }) => {
    const context = await browser.newContext({ colorScheme: mode });
    const practice = newPractice(`Invented Picture ${mode} Clinic`);
    await signInAs(context, newPerson(practice, `Bo Picture ${mode}`, 'PRACTICE_ADMIN'));
    const page = await context.newPage();
    const pictures = () =>
      page
        .locator('svg[data-palette]')
        .evaluateAll((all) =>
          all.map((one) => [
            one.getAttribute('data-palette') ?? '',
            ...[...one.querySelectorAll('rect')].map((rect) => getComputedStyle(rect).fill),
            ...[...one.querySelectorAll('rect, path')].map((part) => getComputedStyle(part).stroke),
          ]),
        );
    const expected = (palette: string) => [
      palette,
      ...['sea', 'paper', 'act'].map((role) => paletteColour(palette, role, mode)),
      ...['soft', 'line', 'ink'].map((role) => paletteColour(palette, role, mode)),
      'none',
    ];
    await page.goto(`${STAFF}/appearance`);
    // The first one is of the practice, which has none yet.
    const all = ['lavender', ...PALETTES].map(expected);
    await expect(radio(page, PRACTICE)).toBeChecked();
    expect(await pictures()).toEqual(all);
    await choose(page, 'Mango');
    await expectPalette(page, 'mango', mode);
    expect(await pictures()).toEqual(all);

    // In the settings of the practice, the picture follows the list.
    await page.goto(`${STAFF}/practice`);
    const list = page.getByRole('combobox', { name: "Colours of your team's screens" });
    await expect(list).toBeVisible();
    await expectPalette(page, 'mango', mode);
    expect(await pictures()).toEqual([expected('lavender')]);
    await list.selectOption('Flamingo');
    expect(await pictures()).toEqual([expected('flamingo')]);
    await expectAccessible(page);
    await context.close();
  });
}

test('a choice shows at once, goes with the person, and stays with nobody else', async ({
  browser,
}) => {
  const practice = newPractice('Invented Choice Clinic');
  const sam = newPerson(practice, 'Sam Choice', 'STAFF');
  const ash = newPerson(practice, 'Ash Choice', 'STAFF');
  const [own, shared] = await Promise.all([
    browser.newContext({ colorScheme: 'light' }),
    browser.newContext({ colorScheme: 'light' }),
  ]);
  await signInAs(own, sam);
  await signInAs(shared, ash);
  const [page, other] = [await own.newPage(), await shared.newPage()];
  await other.goto(STAFF);
  await page.goto(`${STAFF}/appearance`);

  // NONE
  await expect(radio(page, PRACTICE)).toBeChecked();
  await expectPalette(page, 'lavender');

  // CHOOSE: with the keyboard, in both modes, and without loading the page again.
  let loads = 0;
  page.on('load', () => loads++);
  await radio(page, PRACTICE).focus();
  const saved = page.waitForResponse('**/api/staff/palette');
  await page.keyboard.press('ArrowDown');
  await expect(radio(page, 'Clear blue')).toBeChecked();
  await expectPalette(page, 'blue');
  expect((await saved).status()).toBe(200);
  await choose(page, 'Mango');
  await expectPalette(page, 'mango');
  await expectAccessible(page);
  await page.emulateMedia({ colorScheme: 'dark' });
  await expectPalette(page, 'mango', 'dark');
  await page.emulateMedia({ colorScheme: 'light' });
  expect(loads).toBe(0);
  await expectHeading(other, 'Home');
  await expectPalette(other, 'lavender');

  // SHARED: Ash signs out, and Sam uses that computer in two tabs.
  await button(other, 'Sign out').click();
  await expectHeading(other, 'Sign in');
  await signInAs(shared, sam);
  await other.goto(STAFF);
  await expectHeading(other, 'Home');
  await expectPalette(other, 'mango');
  const second = await shared.newPage();
  await second.goto(`${STAFF}/security`);
  await expectHeading(second, 'Account security');
  await expectPalette(second, 'mango');
  await expect.poll(() => kept(second)).toMatch(/^mango\.\d+$/);

  // Nothing stays after signing out in one of them.
  await button(other, 'Sign out').click();
  await expectHeading(other, 'Sign in');
  await expectPalette(other, 'lavender');
  expect(await kept(other)).toBeNull();
  await expectHeading(second, 'Sign in');
  await expectPalette(second, 'lavender');
  expect(await kept(second)).toBeNull();
  await signInAs(shared, ash);
  await other.goto(STAFF);
  await expectHeading(other, 'Home');
  await expectPalette(other, 'lavender');
  await expectPalette(page, 'mango');
  await Promise.all([own.close(), shared.close()]);
});

test('the palette of the practice counts until somebody chooses', async ({ browser }) => {
  const practice = newPractice('Invented Start Clinic');
  const [boss, choosy, easy] = await Promise.all(
    [1, 2, 3].map(() => browser.newContext({ colorScheme: 'light' })),
  );
  if (!boss || !choosy || !easy) {
    throw new Error('Three browsers are needed');
  }
  await signInAs(boss, newPerson(practice, 'Kim Start', 'PRACTICE_ADMIN'));
  await signInAs(choosy, newPerson(practice, 'Sam Start', 'STAFF'));
  await signInAs(easy, newPerson(practice, 'Ash Start', 'STAFF'));
  const [admin, own, never] = [await boss.newPage(), await choosy.newPage(), await easy.newPage()];
  await never.goto(STAFF);
  await own.goto(`${STAFF}/appearance`);
  await choose(own, 'Flamingo');

  await admin.goto(`${STAFF}/practice`);
  const field = admin.getByRole('combobox', { name: "Colours of your team's screens" });
  // Patients never see it: the preview of the practice's own colour is as before, and so is a status.
  await expect(field).toBeVisible();
  const before = await outsideOf(admin);
  // Both previews with what is in them, and the status.
  expect(before.length).toBeGreaterThan(3);
  await field.selectOption('Lagoon');
  await button(admin, 'Save the details').click();
  await expect(admin.getByText('The details are saved.')).toBeVisible();

  // PRACTICE
  await expectPalette(admin, 'lagoon');
  await expectPalette(never, 'lagoon');
  await expectAccessible(admin);
  expect(await outsideOf(admin)).toEqual(before);

  // OWN, and back.
  await expect(own.getByText('This is Lagoon now.')).toBeVisible();
  await expectPalette(own, 'flamingo');
  await choose(own, PRACTICE);
  await expectPalette(own, 'lagoon');
  await field.selectOption('Not chosen, so Lavender');
  await button(admin, 'Save the details').click();
  await expectPalette(own, 'lavender');
  await expectPalette(never, 'lavender');
  await Promise.all([boss, choosy, easy].map((context) => context.close()));
});

/** Every colour in the preview for patients, and in the first status of the checklist. */
const outsideOf = (page: Page) =>
  page.evaluate(() => {
    const status = [...document.querySelectorAll('li span')].find(
      ({ textContent }) => textContent === 'Missing',
    );
    return [...document.querySelectorAll('[data-preview], [data-preview] *'), status].map((one) => {
      if (!one) {
        throw new Error('There is no status');
      }
      const { color, backgroundColor, borderTopColor } = getComputedStyle(one);
      // The border of a status is as its text or the page, and isn't drawn.
      return [one.textContent, color, backgroundColor, one === status ? '' : borderTopColor];
    });
  });

test('a palette that is not saved says so, and the stored one is shown', async ({
  page,
  context,
}) => {
  await signInAs(context, newPerson(newPractice('Invented Offline Clinic'), 'Pat Off', 'STAFF'));
  await page.goto(`${STAFF}/appearance`);
  await choose(page, 'Eucalyptus');
  await page.route('**/api/staff/palette', (route) => route.abort('connectionrefused'));
  await radio(page, 'Sunset').click();
  await expect(page.getByRole('status')).toContainText('your choice of a palette may not be saved');
  await expect(radio(page, 'Eucalyptus')).toBeChecked();
  await expectPalette(page, 'eucalyptus');
  await expectAccessible(page);
});

test('the palette is there before the app starts, and only for whoever is signed in', async ({
  page,
  context,
  browser,
}) => {
  await signInAs(context, newPerson(newPractice('Invented Early Clinic'), 'Jo Early', 'STAFF'));
  await page.goto(`${STAFF}/appearance`);
  await choose(page, 'Lagoon');
  await expect.poll(() => kept(page)).toMatch(/^lagoon\./);

  // Also in a new tab. What the browser paints before the app is there has the colours already.
  const tab = await context.newPage();
  const release = await holdApp(tab);
  await tab.goto(STAFF, { waitUntil: 'commit' });
  await expect(tab.locator('body')).toHaveCSS(
    'background-color',
    paletteColour('lagoon', 'sea', 'light'),
  );
  await expect(tab.locator('#root')).toBeEmpty();
  const reader = await browser.newPage();
  expect(await cornerOf(reader, await tab.screenshot())).toBe(
    paletteColour('lagoon', 'sea', 'light'),
  );
  await reader.close();
  release();
  await expectHeading(tab, 'Home');
  await expectPalette(tab, 'lagoon');

  // An invitation for somebody else on the same computer.
  const early = await holdApp(tab);
  await tab.goto(`${STAFF}/join`, { waitUntil: 'commit' });
  await expect(tab.locator('body')).toHaveCSS('background-color', LAVENDER.light);
  early();
  await expectHeading(tab, 'Join FilesAcross');
  await expectPalette(tab, 'lavender');
});

/** OUTSIDE. */
test('the pages for patients and old practices know only Lavender', async ({ page }) => {
  await page.goto(setting('FILESACROSS_VISITOR_ORIGIN'));
  await page.evaluate(() => {
    document.cookie = '__Host-palette=mango.9999999999999; Path=/; Secure; SameSite=Strict';
    // Even with the name on the page itself, nothing there has other colours.
    document.documentElement.dataset.palette = 'mango';
  });
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  await page.reload();
  await expect(page.getByRole('status')).toHaveText(APPS[1]?.running ?? '?');
  expect(await backgroundOf(page)).toBe(LAVENDER.light);
  await expectReadable(page);

  const built = (app: string) => builtPalettes(join(setting('FILESACROSS_SCREENS'), '..', app));
  const visitor = built('secure-app');
  expect(visitor.files).toBeGreaterThan(2);
  expect(visitor.palettes).toEqual([]);
  // So this way of looking does find them.
  expect(built('staff-app').palettes).toEqual(PALETTES.filter((one) => one !== 'lavender').sort());
});
