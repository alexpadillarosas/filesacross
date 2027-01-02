import { expect } from '@playwright/test';
import { APPS } from './apps';
import { test } from './test';

/** The system of start.sh, with the development servers. */
for (const { name, address, heading, running } of APPS) {
  test(`${name} shows the running system`, async ({ page }) => {
    await page.goto(address);

    await expect(page.getByRole('heading', { level: 1 })).toHaveText(heading, { timeout: 15_000 });
    await expect(page.getByRole('status')).toHaveText(running, { timeout: 15_000 });
  });
}

test('staff-app starts in the mode that was used last', async ({ page }) => {
  const [{ address, heading } = { address: '', heading: '' }] = APPS;
  await page.goto(address);
  await page.evaluate(() => {
    localStorage.setItem('mode', 'dark');
  });
  await page.reload();

  await expect(page.getByRole('heading', { level: 1 })).toHaveText(heading, { timeout: 15_000 });
  await expect(page.locator('html')).toHaveAttribute('data-mode', 'dark');
});
