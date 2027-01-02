import AxeBuilder from '@axe-core/playwright';
import { expect, type Page } from '@playwright/test';
import { appendFileSync, mkdirSync } from 'node:fs';
import { expectReadable } from './contrast';

export function setting(name: string): string {
  const value = process.env[name];
  if (!value) {
    throw new Error(`${name} is missing. Run scripts/e2e.sh`);
  }
  return value;
}

/** What the first page of each app shows while the system runs. Without a problem, staff see none. */
export const APPS = [
  {
    name: 'staff-app',
    address: setting('FILESACROSS_STAFF_ORIGIN'),
    heading: 'Sign in',
    running: '',
    // Chrome writes this for the first question, whether somebody is signed in.
    complaints: ['Failed to load resource: the server responded with a status of 401 ()'],
  },
  {
    name: 'secure-app',
    address: setting('FILESACROSS_VISITOR_ORIGIN'),
    heading: 'Received a request for records?',
    running: 'The system is running',
    complaints: [],
  },
];

/** The Lavender page background, from ui-tokens. Written out, so that a change there is noticed. */
export const LAVENDER = { light: 'rgb(233, 228, 248)', dark: 'rgb(23, 17, 41)' };

export const PROBLEM = 'There is a problem. Please try again soon.';

/** WCAG 2.2 AA. For a page with the colours of the browser, such as a file that somebody saved. */
export async function expectNoViolations(page: Page) {
  const { violations } = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .analyze();
  expect(violations.map(({ id, nodes }) => `${id}: ${nodes.map((n) => n.html).join()}`)).toEqual(
    [],
  );
}

/** The same for a screen of ours, with a contrast of 4.5:1 for text (Q-27). */
export async function expectAccessible(page: Page) {
  await expectNoViolations(page);
  await expectReadable(page);
  await noteHeadings(page);
}

/** scripts/check-screens.mjs looks afterwards whether a screen was never here. */
async function noteHeadings(page: Page) {
  const headings = await page.locator('h1, h2').allInnerTexts();
  const mode = await page.evaluate(() => {
    const { colorScheme } = getComputedStyle(document.documentElement);
    const isDark = matchMedia('(prefers-color-scheme: dark)').matches;
    return /^(light|dark)$/.test(colorScheme) ? colorScheme : isDark ? 'dark' : 'light';
  });
  const browser = page.context().browser()?.browserType().name() ?? 'unknown';
  const folder = setting('FILESACROSS_SCREENS');
  mkdirSync(folder, { recursive: true });
  appendFileSync(`${folder}/${browser} ${mode}.txt`, headings.map((one) => `${one}\n`).join(''));
}
