import { expect } from '@playwright/test';
import { codeOf, untilCodeLasts } from './authenticator';
import { invite, newPractice } from './people';
import { expectScreen, field, MODES, open } from './screens';
import { secret, STAFF } from './steps';
import { test } from './test';

/** What a link shows when something went wrong with it. In every browser, light and dark. */
for (const mode of MODES) {
  test(`a page without its link says so in ${mode}`, async ({ browser }) => {
    const { context, page, mistakes } = await open(browser, mode);
    for (const [path, title, help] of [
      ['set-up', 'Set up your account', 'Open the link from the terminal again.'],
      ['join', 'Join FilesAcross', 'Open the link in your invitation email again.'],
      [
        'reset',
        'Set up your sign-in again',
        'Open the link in the email about your sign-in again.',
      ],
    ] as const) {
      await page.goto(`${STAFF}/${path}`);
      await expect(page.getByRole('status')).toContainText(help);
      await expectScreen(page, title, mode);
    }
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`a set-up whose answer was lost may be ready in ${mode}`, async ({ browser }, {
    project,
  }) => {
    const label = `${project.name} ${mode}`;
    const { context, page, mistakes } = await open(browser, mode);
    await page.goto(invite(newPractice(`Lost ${label} Clinic`), `Io ${label}`).link);
    const key = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    await field(page, 'New password').fill(secret(`a lost ${label} password`));
    await untilCodeLasts();
    await field(page, '6-digit code').fill(secret(codeOf(key)));
    // The server finishes it, and nobody hears about it.
    await page.route('**/api/staff/set-up/finish', async (route) => {
      expect((await route.fetch()).status()).toBe(204);
      await route.abort('connectionreset');
    });
    await field(page, '6-digit code').press('Enter');
    await expect(page.getByRole('alert')).toContainText('There is a problem');
    await page.unroute('**/api/staff/set-up/finish');
    await field(page, '6-digit code').fill(codeOf(key));
    await field(page, '6-digit code').press('Enter');
    await expectScreen(page, 'Your account may be ready', mode);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
