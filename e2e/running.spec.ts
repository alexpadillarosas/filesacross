import { expect } from '@playwright/test';
import { APPS, expectAccessible, LAVENDER, PROBLEM } from './apps';
import { test } from './test';

/** Written out, and not read from config/, so that a change there is noticed here. */
const pageHeaders = (name: string) => ({
  'content-security-policy':
    "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; " +
    // Only this app sends files, straight to the store.
    `connect-src 'self'${name === 'secure-app' ? ' https://127.0.0.1:24333' : ''}; ` +
    // And only this one gets files, straight from the store, each in a frame of its own.
    (name === 'staff-app' ? 'frame-src https://127.0.0.1:24333; ' : '') +
    "base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  'cross-origin-opener-policy': 'same-origin',
  'referrer-policy': 'no-referrer',
  'strict-transport-security': 'max-age=31536000',
  'x-content-type-options': 'nosniff',
  'x-frame-options': 'DENY',
});

for (const { name, address, heading, running, complaints: expected } of APPS) {
  test.describe(name, () => {
    for (const colorScheme of ['light', 'dark'] as const) {
      test(`shows the running system in Lavender ${colorScheme}`, async ({ page }) => {
        const complaints: string[] = [];
        page.on('console', (message) => complaints.push(message.text()));
        page.on('pageerror', (error) => complaints.push(error.message));
        await page.emulateMedia({ colorScheme });
        const answer = await page.goto(address);

        await expect(page.getByRole('heading', { level: 1 })).toHaveText(heading);
        await expect(page.getByRole('status')).toHaveText(running);
        await expect(page.getByRole('main')).toHaveCSS('background-color', LAVENDER[colorScheme]);
        await expectAccessible(page);

        // The strict headers are in force, and nothing on the page breaks them.
        expect(answer?.headers()).toMatchObject(pageHeaders(name));
        // Passkeys only in the app for staff.
        const where = name === 'staff-app' ? '(self)' : '()';
        expect(answer?.headers()['permissions-policy']).toBe(
          `publickey-credentials-create=${where}, publickey-credentials-get=${where}`,
        );
        expect(complaints).toEqual(expected);
      });

      test(`shows a problem in ${colorScheme} when the server is unreachable`, async ({ page }) => {
        await page.emulateMedia({ colorScheme });
        await page.route('**/api/**', (route) => route.abort('connectionrefused'));
        await page.goto(address);

        await expect(page.getByRole('status')).toHaveText(PROBLEM);
        await expectAccessible(page);

        await page.unroute('**/api/**');
        await expect(page.getByRole('status')).toHaveText(running, { timeout: 10_000 });
      });
    }

    test('says neither before the first answer', async ({ page }) => {
      await page.route('**/api/**', () => undefined);
      await page.goto(address);

      await expect(page.getByRole('status')).toHaveText('Checking the system');
      await expectAccessible(page);
    });

    test('notices within 10 seconds that a request is never answered', async ({ page }) => {
      await page.goto(address);
      await expect(page.getByRole('status')).toHaveText(running);

      await page.route('**/api/**', () => undefined);
      await expect(page.getByRole('status')).toHaveText(PROBLEM, { timeout: 10_000 });
    });

    test('reaches only its own API', async ({ page }) => {
      await page.goto(address);
      const other = name === 'staff-app' ? '/api/visitor/status' : '/api/staff/status';

      expect(await page.evaluate(async (path) => (await fetch(path)).status, other)).toBe(404);
    });
  });
}
