import { expect, type Browser, type BrowserContextOptions, type Page } from '@playwright/test';
import { expectAccessible, LAVENDER } from './apps';
import { backgroundOf } from './people';
import { expectHeading } from './steps';

export const MODES = ['light', 'dark'] as const;
export type Mode = (typeof MODES)[number];

export const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true });
export const link = (page: Page, name: string) => page.getByRole('link', { name, exact: true });
export const field = (page: Page, name: string) => page.getByRole('textbox', { name, exact: true });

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
