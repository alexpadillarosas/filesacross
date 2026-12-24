import { expect, test } from '@playwright/test';
import { APPS } from './apps';

/** The system of start.sh, with the development servers. */
for (const { name, address, heading, running } of APPS) {
  test(`${name} shows the running system`, async ({ page }) => {
    await page.goto(address);

    await expect(page.getByRole('heading', { level: 1 })).toHaveText(heading, { timeout: 15_000 });
    await expect(page.getByRole('status')).toHaveText(running, { timeout: 15_000 });
  });
}
