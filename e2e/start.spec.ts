import { expect, test } from '@playwright/test';
import { APPS, RUNNING } from './apps';

/** The system of start.sh, with the development servers. */
for (const { name, address } of APPS) {
  test(`${name} shows the running system`, async ({ page }) => {
    await page.goto(address);

    await expect(page.getByRole('heading', { level: 1 })).toHaveText('FilesAcross');
    await expect(page.getByRole('status')).toHaveText(RUNNING, { timeout: 15_000 });
  });
}
