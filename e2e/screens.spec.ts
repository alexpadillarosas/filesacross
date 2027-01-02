/**
 * Every screen in the browsers that aren't Chrome, light and dark, with the most important steps:
 * setting up, signing in, and one form of each kind. sign-in.spec.ts does all the steps in Chrome.
 * With the keyboard, because the mouse of Playwright's WebKit misses its targets on some Macs.
 */
import { expect, type Page } from '@playwright/test';
import { APPS, expectAccessible, LAVENDER, PROBLEM } from './apps';
import { expectReadable, paletteColour } from './contrast';
import { codeOf, untilCodeLasts } from './authenticator';
import { cornerOf, holdApp } from './firstFrame';
import { backgroundOf, invite, linkFor, newPerson, newPractice } from './people';
import { button, expectEverySetting, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';
import { test } from './test';

/** How every button, link and field looks with the focus, and under the mouse. */
async function expectReadableStates(page: Page, hasMouse: boolean) {
  for (const one of await page.locator('a, button, input, select').all()) {
    if (await one.isVisible()) {
      if (hasMouse) {
        await one.hover();
        await expectReadable(page);
        // Away, so that the next look shows only the focus.
        await page.mouse.move(0, 0);
      }
      await one.focus();
      await expectReadable(page);
    }
  }
}

/** The new codes are on the screen. Reads them, and says that they are saved. */
async function confirmCodes(page: Page): Promise<string[]> {
  await expect(page.getByRole('listitem')).toHaveCount(10);
  await expectAccessible(page);
  const codes = await page.getByRole('listitem').allInnerTexts();
  codes.forEach((code) => secret(code));
  await page.getByRole('checkbox', { name: 'I have saved these codes' }).press('Space');
  await expectReadable(page);
  await button(page, 'Continue').press('Enter');
  await expect(page.getByRole('listitem')).toHaveCount(0);
  return codes;
}

for (const mode of MODES) {
  test(`every screen of a practice in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const label = `${project.name} ${mode}`;
    const hasMouse = project.name !== 'webkit';
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Invented ${label} Clinic`);
    const admin = invite(practice, `Kim ${label}`);
    const colleague = newPerson(practice, `Lee ${label}`, 'STAFF');
    const waiting = newPerson(practice, `Pat ${label}`, 'STAFF');
    inDatabase(`UPDATE core.person SET reset_at = now() WHERE email = '${waiting.email}'`);

    // Setting up, with an invitation.
    await page.goto(admin.link);
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectScreen(page, 'Join FilesAcross', mode);
    const key = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    const password = secret(`an invented ${label} password`);
    await untilCodeLasts();
    await field(page, 'New password').fill('too short');
    await field(page, '6-digit code').fill(secret(codeOf(key, 1)));
    await field(page, '6-digit code').press('Enter');
    await expect(page.getByRole('alert')).toContainText('too short');
    await expectAccessible(page);
    await field(page, 'New password').fill(password);
    await field(page, 'New password').press('Enter');
    await expectScreen(page, 'Save your recovery codes', mode);
    await button(page, 'Show my codes').press('Enter');
    const codes = await confirmCodes(page);
    await expectScreen(page, 'Home', mode);
    await expectReadableStates(page, hasMouse);
    await page.goto(admin.link);
    await expect(page.getByRole('status')).toContainText("can't be used");
    await expectAccessible(page);

    // Signing in.
    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await button(page, 'Sign out').press('Enter');
    await expectScreen(page, 'Sign in', mode);
    await expectReadableStates(page, hasMouse);
    await field(page, 'Email address').fill(admin.email);
    await field(page, 'Password').fill(password);
    await button(page, 'Sign in').press('Enter');
    await expect(page.getByRole('alert')).toContainText('Fill in your email address');
    await expectAccessible(page);
    await untilCodeLasts();
    await field(page, '6-digit code').fill(secret(codeOf(key)));
    await field(page, '6-digit code').press('Enter');
    await expectHeading(page, 'Home');

    // One form of the settings, and one of the people.
    await link(page, 'Practice settings').press('Enter');
    await expect(page.getByText('6 things are still missing')).toBeVisible();
    await expectScreen(page, 'Practice settings', mode);
    await field(page, 'Listed phone number').fill(secret('(02) 5550 1234'));
    await field(page, 'Listed phone number').press('Enter');
    await expect(page.getByText('The details are saved.')).toBeVisible();
    await expectAccessible(page);
    await expectReadableStates(page, hasMouse);
    await link(page, 'Back to Home').press('Enter');
    await expectEverySetting(page, () => link(page, 'Times and limits').press('Enter'));
    await button(page, 'Change: Time to undo sending').press('Enter');
    await expect(page.getByText('Nobody has changed this yet.')).toBeVisible();
    await expectScreen(page, 'Times and limits', mode);
    await field(page, 'New time in seconds').fill('20');
    await field(page, 'New time in seconds').press('Enter');
    await expect(page.getByText('Saved. The value is 20 seconds now.')).toBeFocused();
    await expectAccessible(page);
    await button(page, 'Change: Time to sign a Request').press('Enter');
    await expect(page.getByText(/ 0 Requests are open now\.$/)).toBeVisible();
    await page.getByLabel('Also change the deadlines of open Requests').press('Space');
    await expectAccessible(page);
    await field(page, 'New time in days').press('Enter');
    await expect(page.getByText(/^Saved\. The value is \d+ days now\./)).toBeFocused();
    await link(page, 'Back to Home').press('Enter');
    await link(page, 'People').press('Enter');
    await expect(page.getByRole('listitem')).toHaveCount(3);
    await expectScreen(page, 'People', mode);
    await button(page, 'Invite somebody').press('Enter');
    await expectScreen(page, 'Invite somebody', mode);
    await field(page, 'Name of the person').fill(secret(`Max ${label}`));
    await field(page, 'Email address').fill(secret(`max.${project.name}.${mode}@clinic.example`));
    await page.getByRole('combobox', { name: 'Role' }).selectOption('Staff');
    await button(page, 'Send the invitation').press('Enter');
    await expect(page.getByRole('status')).toContainText('is on its way');
    await expectScreen(page, 'People', mode);
    await button(page, `Send again or cancel: Max ${label}`).press('Enter');
    await expectScreen(page, 'Change an invitation', mode);
    await button(page, 'Back to the people').press('Enter');
    await button(page, `Change or remove: ${colleague.name}`).press('Enter');
    await expectScreen(page, 'Change a person', mode);
    await button(page, 'Remove from the practice').press('Enter');
    await expectScreen(page, 'Remove this person?', mode);
    await button(page, 'Keep, and go back to the people').press('Enter');
    await button(page, `Change or remove: ${colleague.name}`).press('Enter');
    await button(page, 'Reset the sign-in').press('Enter');
    await expectScreen(page, 'Reset this sign-in?', mode);
    await button(page, 'Back to the people').press('Enter');
    await button(page, `Change or remove: ${waiting.name}`).press('Enter');
    await button(page, 'Send another link to set up the sign-in').press('Enter');
    await expectScreen(page, 'Send another link?', mode);
    await button(page, 'Back to the people').press('Enter');
    await button(page, `Change or remove: ${admin.name}`).press('Enter');
    await button(page, 'Change the role to Staff').press('Enter');
    await expectScreen(page, 'Change your role to Staff?', mode);
    await button(page, 'Keep, and go back to the people').press('Enter');
    await button(page, `Change or remove: ${admin.name}`).press('Enter');
    await button(page, 'Remove from the practice').press('Enter');
    await expectScreen(page, 'Remove yourself?', mode);

    await page.goto(`${STAFF}/security`);
    await expectScreen(page, 'Account security', mode);
    await button(page, 'Change my password').press('Enter');
    await expectScreen(page, 'Change your password', mode);

    // The other mode, by choice. What the browser paints first when the page loads again has it too.
    const other = mode === 'light' ? 'dark' : 'light';
    await page.goto(`${STAFF}/appearance`);
    await expect(page.getByRole('radio', { name: 'System' })).toBeChecked();
    await expectScreen(page, 'Colours', mode);
    const saved = page.waitForResponse('**/api/staff/mode');
    await page.getByRole('radio', { name: mode === 'light' ? 'Dark' : 'Light' }).press('Space');
    expect((await saved).status()).toBe(200);
    await expectScreen(page, 'Colours', other);
    const release = await holdApp(page);
    await page.reload({ waitUntil: 'commit' });
    await expect(page.locator('body')).toHaveCSS('background-color', LAVENDER[other]);
    await expect(page.locator('#root')).toBeEmpty();
    // Nor does it change when the app starts, before the server says who is signed in.
    await page.route('**/api/staff/session', () => undefined);
    release();
    await expect(page.getByRole('status')).toHaveText('Checking the system');
    const reader = await browser.newPage();
    expect(mistakes).toEqual([]);
    const picture = await page.screenshot();
    // For a picture Playwright adds a style of its own, which our strict headers refuse.
    mistakes.length = 0;
    expect(await cornerOf(reader, picture)).toBe(LAVENDER[other]);
    await reader.close();
    await page.unroute('**/api/staff/session');
    await expectHeading(page, 'Colours');
    // Signing out too early would leave the other one stored.
    const savedAgain = page.waitForResponse('**/api/staff/mode');
    await page.getByRole('radio', { name: 'System' }).press('Space');
    expect((await savedAgain).status()).toBe(200);
    await expect.poll(() => backgroundOf(page)).toBe(LAVENDER[mode]);
    // Another palette, and back to the one of the practice. palette.spec.ts tries them all in Chrome.
    await page.getByRole('radio', { name: 'Sea', exact: true }).press('Space');
    await expect.poll(() => backgroundOf(page)).toBe(paletteColour('sea', 'sea', mode));
    await expectReadable(page);
    await expect.poll(() => page.evaluate(() => document.cookie)).toContain('__Host-palette=sea.');
    await page.reload();
    await expect(page.getByRole('radio', { name: 'Sea', exact: true })).toBeChecked();
    expect(await backgroundOf(page)).toBe(paletteColour('sea', 'sea', mode));
    await page.getByRole('radio', { name: 'Same as my practice' }).press('Space');
    await expect.poll(() => backgroundOf(page)).toBe(LAVENDER[mode]);
    await link(page, 'Back to Home').press('Enter');

    // A lost phone, and a reset.
    await button(page, 'Sign out').press('Enter');
    await button(page, 'I lost my phone: use a recovery code').press('Enter');
    await expectAccessible(page);
    await field(page, 'Email address').fill(admin.email);
    await field(page, 'Password').fill(password);
    await field(page, 'Recovery code').fill(codes[0] ?? '');
    await field(page, 'Recovery code').press('Enter');
    await expectScreen(page, 'Connect a new authenticator app', mode);
    await button(page, 'Show the key').press('Enter');
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectAccessible(page);
    const newKey = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    await untilCodeLasts();
    await field(page, '6-digit code').fill(secret(codeOf(newKey, 1)));
    await field(page, '6-digit code').press('Enter');
    await expectHeading(page, 'Save your recovery codes');
    await button(page, 'Show my codes').press('Enter');
    await confirmCodes(page);
    await expectHeading(page, 'Home');

    // New codes, and all computers forgotten.
    await link(page, 'Account security').press('Enter');
    await expectHeading(page, 'Account security');
    await field(page, 'Password').fill(password);
    await untilCodeLasts();
    await field(page, '6-digit code').fill(secret(codeOf(newKey)));
    await field(page, '6-digit code').press('Enter');
    await expectScreen(page, 'Save your recovery codes', mode);
    await confirmCodes(page);
    await expect(page.getByRole('status')).toContainText('Your new codes are saved');
    await expectScreen(page, 'Account security', mode);
    await button(page, 'Forget all my computers').press('Enter');
    await expect(page.getByText('All computers are forgotten')).toBeVisible();
    await expectAccessible(page);
    await context.clearCookies();
    await page.goto(linkFor(colleague.email, 'reset'));
    await expectScreen(page, 'Set up your sign-in again', mode);

    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the first pages in ${mode}`, async ({ browser }) => {
    const { context, page, mistakes } = await open(browser, mode);
    for (const { name, address, heading, running } of APPS) {
      await page.goto(address);
      await expect(page.getByRole('status')).toHaveText(running);
      await expectScreen(page, heading, mode);
      await page.route('**/api/**', (route) => route.abort('connectionrefused'));
      await expect(page.getByRole('status')).toHaveText(PROBLEM, { timeout: 10_000 });
      await expectAccessible(page);
      if (name === 'staff-app') {
        // Until it knows whether somebody is signed in, it shows only its name.
        await page.reload();
        await expect(page.getByRole('status')).toHaveText(PROBLEM, { timeout: 10_000 });
        await expectScreen(page, 'FilesAcross', mode);
      }
      await page.unroute('**/api/**');
    }
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
