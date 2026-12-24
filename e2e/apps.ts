import AxeBuilder from '@axe-core/playwright';
import { expect, type Page } from '@playwright/test';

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
    complaints: [
      'Failed to load resource: the server responded with a status of 401 (Unauthorized)',
    ],
  },
  {
    name: 'secure-app',
    address: setting('FILESACROSS_VISITOR_ORIGIN'),
    heading: 'FilesAcross',
    running: 'The system is running',
    complaints: [],
  },
];

export const PROBLEM = 'There is a problem. Please try again soon.';

/** WCAG 2.2 AA, which includes a contrast of 4.5:1 for text (Q-27). */
export async function expectAccessible(page: Page) {
  const { violations } = await new AxeBuilder({ page })
    .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'])
    .analyze();
  expect(violations.map(({ id, nodes }) => `${id}: ${nodes.map((n) => n.html).join()}`)).toEqual(
    [],
  );
}
