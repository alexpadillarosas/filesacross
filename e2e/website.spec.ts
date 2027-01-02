/** The public website in every browser. No server runs, and nothing outside may be asked. */
import AxeBuilder from '@axe-core/playwright';
import { expect, type Browser, type BrowserContextOptions, type Page } from '@playwright/test';
import { readFirstPages, readPages } from '../config/website';
import { WEBSITE_HEADERS } from '../config/page-headers';
import { builtPalettes } from './builtPalettes';
import { expectReadable } from './contrast';
import { test } from './test';

const SITE = process.env.FILESACROSS_WEBSITE ?? 'http://127.0.0.1:15213';
const NEXT = 'https://secure.filesacross.com/';
const REFERENCE = '/received-a-request.html';
/** From the folder, so that a new page can't be forgotten. "first/" is the website of before. */
const PAGES = [...readPages(), ...readFirstPages()].map((page) => `/${page}`);
/** The same pages with a long name and address in place of the marks of a draft. */
const FILLED = PAGES.map((page) => `/filled${page}`);
const LAVENDER = { light: 'rgb(255, 255, 255)', dark: 'rgb(40, 32, 67)' };

/** A page that notes what it asks for, and its mistakes. The next address only pretends. */
async function open(browser: Browser, options: BrowserContextOptions = {}) {
  const context = await browser.newContext(options);
  const asked: string[] = [];
  const mistakes: string[] = [];
  await context.route(/^https?:/, async (route) => {
    const address = route.request().url();
    asked.push(address);
    if (address.startsWith(`${SITE}/`)) {
      await route.continue();
    } else {
      await route.fulfill({ contentType: 'text/html', body: '<h1>The next page</h1>' });
    }
  });
  const page = await context.newPage();
  page.on('pageerror', (error) => mistakes.push(error.message));
  page.on('console', (message) => {
    // Firefox asks for a small picture of the website that no page names.
    if (
      /content.security.policy|refused to (load|apply|execute)/i.test(message.text()) &&
      !message.text().includes('/favicon.ico')
    ) {
      mistakes.push(message.text());
    }
  });
  return { context, page, asked, mistakes };
}

async function expectAccessible(page: Page) {
  const { violations } = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .analyze();
  expect(violations.map(({ id, nodes }) => `${id}: ${nodes.map((n) => n.html).join()}`)).toEqual(
    [],
  );
  await expectReadable(page);
}

const widthsOf = (page: Page) =>
  page.evaluate(() => ({
    window: document.documentElement.clientWidth,
    page: document.documentElement.scrollWidth,
  }));

for (const colorScheme of ['light', 'dark'] as const) {
  test(`every page is accessible in ${colorScheme}, and asks only this website`, async ({
    browser,
    browserName,
  }) => {
    test.setTimeout(240_000);
    const { context, page, asked, mistakes } = await open(browser, { colorScheme });
    for (const path of [...PAGES, ...FILLED]) {
      await page.goto(SITE + path);
      await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1);
      await expect(page.getByRole('main')).toHaveCount(1);
      await expect(page.locator('body')).toHaveCSS('background-color', LAVENDER[colorScheme]);
      await expectAccessible(page);
      for (const one of await page.locator('a, button, input').all()) {
        if (await one.isVisible()) {
          await one.focus();
          await expect(one).toHaveCSS('outline-style', 'solid');
          await expectReadable(page);
          // The mouse of Playwright's WebKit misses its targets on some Macs.
          if (browserName !== 'webkit') {
            await one.hover();
            await expectReadable(page);
            await page.mouse.move(0, 0);
          }
        }
      }
    }
    expect(asked.filter((address) => !address.startsWith(`${SITE}/`))).toEqual([]);
    expect(await context.cookies()).toEqual([]);
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

test('every page fits a small phone, and text twice as large', async ({ browser }) => {
  test.setTimeout(180_000);
  const { context, page } = await open(browser, { viewport: { width: 320, height: 640 } });
  for (const [width, size] of [
    [320, '100%'],
    [1280, '200%'],
    [320, '200%'],
  ] as const) {
    await page.setViewportSize({ width, height: 640 });
    for (const path of [...PAGES, ...FILLED]) {
      await page.goto(SITE + path);
      // As the setting of the browser does it. Our strict headers refuse a style in the page.
      await page.evaluate((fontSize) => {
        document.documentElement.style.fontSize = fontSize;
      }, size);
      const widths = await widthsOf(page);
      expect(widths.page, `${path}, ${String(width)}, ${size}`).toBeLessThanOrEqual(widths.window);
      // Nothing is cut off inside its own box either.
      const cut = await page.locator('h1, h2, h3, p, li, a, button').evaluateAll((all) =>
        all
          .filter((one) => one.checkVisibility() && !one.matches('.skip'))
          .filter((one) => {
            const { left, right } = one.getBoundingClientRect();
            return left < 0 || right > document.documentElement.clientWidth + 1;
          })
          .map((one) => one.outerHTML),
      );
      expect(cut, `${path}, ${String(width)}, ${size}`).toEqual([]);
    }
  }
  await context.close();
});

test('every link has a page, and leads nowhere unexpected', async ({ browser, request }) => {
  const { context, page } = await open(browser);
  const outside = new Set<string>();
  for (const path of PAGES) {
    await page.goto(SITE + path);
    const links = await page
      .locator('a')
      .evaluateAll((all) => all.map((one) => (one as HTMLAnchorElement).href));
    for (const link of links) {
      if (link.startsWith(`${SITE}/`)) {
        expect((await request.get(link)).status(), `${path}: ${link}`).toBe(200);
        const { hash } = new URL(link);
        if (hash) {
          await expect(page.locator(hash)).toHaveCount(1);
        }
      } else {
        outside.add(link);
      }
    }
  }
  expect([...outside].sort()).toEqual([NEXT, 'https://www.oaic.gov.au/']);
  await context.close();
});

test('the menu says where one is', async ({ page }) => {
  for (const name of ['Home', 'Received a request?', 'Security', 'Privacy', 'Terms']) {
    await page.goto(`${SITE}/`);
    const menu = page.getByRole('navigation', { name: 'Main' });
    await menu.getByRole('link', { name, exact: true }).press('Enter');
    await expect(menu.locator('[aria-current=page]')).toHaveText(name);
  }
});

test('the keyboard reaches everything, in the order of the page', async ({ page, browserName }) => {
  // On a Mac, Safari leaves out links with Tab alone, as its users know it.
  const isSafari = browserName === 'webkit' && process.platform === 'darwin';
  const tab = isSafari ? 'Alt+Tab' : 'Tab';
  await page.goto(SITE + REFERENCE);
  await page.keyboard.press(tab);
  const skip = page.getByRole('link', { name: 'Skip to the content' });
  await expect(skip).toBeFocused();
  await expect(skip).toBeInViewport();
  await page.keyboard.press('Enter');
  await expect(page.getByRole('main')).toBeFocused();
  await page.keyboard.press(tab);
  await expect(page.getByRole('textbox', { name: 'Reference' })).toBeFocused();
  await page.keyboard.press(tab);
  await expect(page.getByRole('button', { name: 'Continue' })).toBeFocused();
});

for (const path of ['/', REFERENCE]) {
  test(`a typed Reference goes on behind #, and isn't in a request, cookie or store: ${path}`, async ({
    browser,
  }) => {
    const { context, page, asked, mistakes } = await open(browser);
    await page.goto(SITE + path);
    const field = page.getByRole('textbox', { name: 'Reference' });
    await expect(field).toHaveAccessibleDescription(/looks like 7KQ-4TX/);

    // Empty: says so, and goes nowhere.
    await field.press('Enter');
    await expect(page.getByRole('alert')).toHaveText('Type the reference from the email.');
    await expect(field).toBeFocused();
    await expect(field).toHaveAttribute('aria-invalid', 'true');
    await expectAccessible(page);

    // Not checked here, whatever it is.
    await field.fill('  7kq 4tx&é#/ ');
    await field.press('Enter');
    await page.waitForURL(`${NEXT}**`);
    expect(page.url()).toBe(`${NEXT}#reference=7kq%204tx%26%C3%A9%23%2F`);
    expect(new URLSearchParams(new URL(page.url()).hash.slice(1)).get('reference')).toBe(
      '7kq 4tx&é#/',
    );
    // What follows # stays in the browser, so no server got it.
    expect(asked.filter((address) => /7kq/i.test(address))).toEqual([]);
    expect(asked).toContain(NEXT);

    await page.goBack();
    await expect(field).toHaveValue('');
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
    expect(await context.cookies()).toEqual([]);

    await field.fill('7KQ-4TX');
    await page.getByRole('button', { name: 'Continue' }).press('Enter');
    await page.waitForURL(`${NEXT}#reference=7KQ-4TX`);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}

test('a page that comes back from memory has an empty box and no message', async ({ page }) => {
  await page.goto(SITE + REFERENCE);
  const field = page.getByRole('textbox', { name: 'Reference' });
  await field.press('Enter');
  await expect(page.getByRole('alert')).toHaveText('Type the reference from the email.');
  await field.fill('7KQ-4TX');
  // What the browser says when it keeps the page for "Back".
  await page.evaluate(() =>
    dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })),
  );
  await expect(field).toHaveValue('');
  // Hidden while it is empty, so it has no role then.
  await expect(page.locator('#reference-problem')).toHaveText('');
  await expect(field).not.toHaveAttribute('aria-invalid');
});

test('the box works in a browser without toWellFormed, also with half a sign', async ({ page }) => {
  await page.addInitScript(() => {
    Reflect.deleteProperty(String.prototype, 'toWellFormed');
  });
  await page.route(`${NEXT}**`, (route) =>
    route.fulfill({ contentType: 'text/html', body: '<h1>The next page</h1>' }),
  );
  await page.goto(SITE + REFERENCE);
  const field = page.getByRole('textbox', { name: 'Reference' });
  await field.evaluate((one) => {
    (one as HTMLInputElement).value = '7KQ\ud83d-4TX';
  });
  await field.press('Enter');
  await page.waitForURL(`${NEXT}#reference=7KQ%EF%BF%BD-4TX`);
});

test('while the server is down, every page and the box still work', async ({ browser }) => {
  const { context, page } = await open(browser);
  // Nothing but the website answers: not app. or secure., nor anything else.
  await context.unrouteAll();
  await context.route(
    (address) => address.origin !== SITE,
    (route) => route.abort('connectionrefused'),
  );
  for (const path of PAGES) {
    expect((await page.goto(SITE + path))?.status(), path).toBe(200);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await expect(page.locator('body')).toHaveCSS('background-color', LAVENDER.light);
  }
  await page.goto(SITE + REFERENCE);
  const next = page.waitForEvent('requestfailed');
  await page.getByRole('textbox', { name: 'Reference' }).fill('7KQ-4TX');
  await page.getByRole('textbox', { name: 'Reference' }).press('Enter');
  expect((await next).url()).toMatch(/^https:\/\/secure\.filesacross\.com\//);
  await context.close();
});

test('without scripts there is a link in place of the box', async ({ browser }) => {
  const { context, page } = await open(browser, { javaScriptEnabled: false });
  for (const path of ['/', REFERENCE]) {
    await page.goto(SITE + path);
    await expect(page.getByRole('textbox')).toHaveCount(0);
    await expect(page.getByRole('button')).toHaveCount(0);
    const link = page.getByRole('link', { name: 'Go to secure.filesacross.com' });
    await expect(link).toBeVisible();
    await expect(link).toHaveAttribute('href', NEXT);
  }
  await context.close();
});

test('with scripts there is only the box', async ({ page }) => {
  await page.goto(SITE + REFERENCE);
  await expect(page.getByRole('button', { name: 'Continue' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Go to secure.filesacross.com' })).toBeHidden();
});

test('sends the strict headers, and no page for an unknown address', async ({ request }) => {
  const answer = await request.get(`${SITE}/`);
  for (const [name, value] of Object.entries(WEBSITE_HEADERS)) {
    expect(answer.headers()[name.toLowerCase()], name).toBe(value);
  }
  expect((await request.get(`${SITE}/unknown`)).status()).toBe(404);
});

test('drafts say that they are drafts', async ({ page }) => {
  for (const path of ['/privacy.html', '/terms.html']) {
    await page.goto(SITE + path);
    await expect(page.getByText('This is a draft.')).toBeVisible();
    await expect(page.getByText('[legal business name]').first()).toBeVisible();
  }
});

/** Story 8.1. scripts/website.sh built all of them here. That the search finds them: palette.spec.ts. */
test('no finished file has a palette of the staff screens', () => {
  const { files, palettes } = builtPalettes('target/website-e2e');
  expect(files).toBeGreaterThan(PAGES.length + FILLED.length);
  expect(palettes).toEqual([]);
});
