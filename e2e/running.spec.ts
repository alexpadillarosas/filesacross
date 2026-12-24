import { expect, test } from '@playwright/test';
import { APPS, expectAccessible, PROBLEM, RUNNING } from './apps';

/** The Lavender page background, from ui-tokens. */
const LAVENDER = { light: 'rgb(233, 228, 248)', dark: 'rgb(23, 17, 41)' };

for (const { name, address } of APPS) {
  test.describe(name, () => {
    for (const colorScheme of ['light', 'dark'] as const) {
      test(`shows the running system in Lavender ${colorScheme}`, async ({ page }) => {
        const complaints: string[] = [];
        page.on('console', (message) => complaints.push(message.text()));
        page.on('pageerror', (error) => complaints.push(error.message));
        await page.emulateMedia({ colorScheme });
        const answer = await page.goto(address);

        await expect(page.getByRole('heading', { level: 1 })).toHaveText('FilesAcross');
        await expect(page.getByRole('status')).toHaveText(RUNNING);
        await expect(page.getByRole('main')).toHaveCSS('background-color', LAVENDER[colorScheme]);
        await expectAccessible(page);

        // The strict policy is in force, and nothing on the page breaks it.
        const policy = answer?.headers()['content-security-policy'];
        expect(policy).toContain("default-src 'none'");
        expect(policy).toContain("frame-ancestors 'none'");
        expect(complaints).toEqual([]);
      });

      test(`shows a problem in ${colorScheme} when the server is unreachable`, async ({ page }) => {
        await page.emulateMedia({ colorScheme });
        await page.route('**/api/**', (route) => route.abort('connectionrefused'));
        await page.goto(address);

        await expect(page.getByRole('status')).toHaveText(PROBLEM);
        await expectAccessible(page);

        await page.unroute('**/api/**');
        await expect(page.getByRole('status')).toHaveText(RUNNING, { timeout: 10_000 });
      });
    }

    test('says neither before the first answer', async ({ page }) => {
      await page.route('**/api/**', () => undefined);
      await page.goto(address);

      await expect(page.getByRole('status')).toHaveText('Checking the system');
      await expectAccessible(page);
    });

    test('reaches only its own API', async ({ page }) => {
      await page.goto(address);
      const other = name === 'staff-app' ? '/api/visitor/status' : '/api/staff/status';

      expect(await page.evaluate(async (path) => (await fetch(path)).status, other)).toBe(404);
    });
  });
}
