import { expect, type Browser, type BrowserContextOptions, type Page } from '@playwright/test';
import { expectAccessible, LAVENDER } from './apps';
import { backgroundOf } from './people';
import { expectHeading } from './steps';

export const MODES = ['light', 'dark'] as const;
export type Mode = (typeof MODES)[number];

export const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
export const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true });
export const field = (page: Page, name: string) => page.getByRole('textbox', { name, exact: true });

/** The page shows as many settings as the server has, each with its way to change it. */
export async function expectEverySetting(page: Page, open: () => Promise<unknown>) {
  const answer = page.waitForResponse(/\/api\/staff\/(practices\/[^/]+\/)?settings$/);
  await open();
  const { settings } = (await (await answer).json()) as {
    settings: { lowest: number; highest: number }[];
  };
  expect(settings.length).toBeGreaterThan(0);
  await expect(page.getByRole('heading', { level: 3 })).toHaveCount(settings.length);
  await expect(page.getByRole('button', { name: /^Change: / })).toHaveCount(
    settings.filter(({ lowest, highest }) => lowest < highest).length,
  );
}

/** The page has this title and the colours of the mode, and axe finds nothing. */
export async function expectScreen(page: Page, title: string, mode: Mode) {
  await expectHeading(page, title);
  expect(await backgroundOf(page)).toBe(LAVENDER[mode]);
  await expectAccessible(page);
}

/** Errors of the page itself. The words of the browser about refused requests differ. */
export async function open(
  browser: Browser,
  colorScheme: Mode,
  device: BrowserContextOptions = {},
) {
  const context = await browser.newContext({ ...device, colorScheme });
  const page = await context.newPage();
  const mistakes: string[] = [];
  page.on('pageerror', (error) => mistakes.push(error.message));
  page.on('console', (message) => {
    if (/content.security.policy|refused to (load|apply|execute)/i.test(message.text())) {
      mistakes.push(message.text());
    }
  });
  return { context, page, mistakes };
}
