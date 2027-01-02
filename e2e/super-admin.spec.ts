import { expect, test, type Browser } from '@playwright/test';
import { expectAccessible } from './apps';
import { decideAddresses } from './changing';
import { decideEntries } from './deciding';
import {
  checkCompletely,
  invite,
  linkFor,
  newOldPractice,
  newPerson,
  newPractice,
  newWaitingCall,
  signInAs,
} from './people';
import { helpPractices } from './helping';
import { addAnAddress } from './publicPages';
import {
  button,
  expectEverySetting,
  expectScreen,
  field,
  link,
  MODES,
  open,
  type Mode,
} from './screens';
import { expectHeading, secret, STAFF, SUPER_ADMIN } from './steps';
import { stopPractices } from './stopping';
import { findWhatIsStuck } from './supporting';

/** Right by their check digits, but of nobody. */
const ABNS = {
  'firefox light': '98 999 999 903',
  'firefox dark': '79 999 999 904',
  'webkit light': '60 999 999 905',
  'webkit dark': '41 999 999 906',
};

const passkey = (name: string) => ({
  ...{ id: '0190c1a0-0000-7000-8000-00000000000a', name, canBeCopied: true },
  ...{ addedAt: '2026-12-24T01:00:00Z', ofThisSession: false },
});

const labelOf = ({ name }: { name: string }, mode: Mode) => `${name.replace(/ .*/, '')} ${mode}`;

async function openAsSuperAdmin(browser: Browser, mode: Mode) {
  const opened = await open(browser, mode);
  await signInAs(opened.context, { email: SUPER_ADMIN });
  return opened;
}

/**
 * The screens of the Super Admin in the browsers that aren't Chrome. They run after sign-in.spec.ts,
 * which makes the only Super Admin and ends every session of that account. Several tests, because one
 * with all of it took longer than its limit in WebKit.
 */
for (const mode of MODES) {
  test(`the Super Admin's practices and settings in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const label = labelOf(project, mode);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await page.goto(STAFF);
    await expectScreen(page, 'Home', mode);
    await link(page, 'Practices').press('Enter');
    await expect(button(page, 'Add a practice')).toBeVisible();
    await expectScreen(page, 'Practices', mode);

    // One form.
    const name = secret(`Added ${label} Clinic`);
    await button(page, 'Add a practice').press('Enter');
    await expectScreen(page, 'Add a practice', mode);
    await field(page, 'Name of the practice').fill(name);
    await field(page, 'ABN').fill(secret(ABNS[label as keyof typeof ABNS]));
    await field(page, 'ABN').press('Enter');
    await expect(page.getByRole('status')).toHaveText(`${name} was added.`);
    await expectAccessible(page);
    await link(page, `Checks of ${name}`).press('Enter');
    await expect(page.getByText('What you check')).toBeVisible();
    await expectScreen(page, 'Checks of a practice', mode);
    await link(page, 'Back to the practices').press('Enter');
    await link(page, `People of ${name}`).press('Enter');
    await expect(page.getByText('Nobody belongs to this practice yet')).toBeVisible();
    await expectScreen(page, 'People', mode);
    await button(page, 'Invite a Practice Admin').press('Enter');
    await expectScreen(page, 'Invite a Practice Admin', mode);

    // The people of a practice that has some.
    const practice = newPractice(`Led ${label} Clinic`);
    const guest = invite(practice, `Uma ${label}`);
    const admin = newPerson(practice, `Bo ${label}`, 'PRACTICE_ADMIN');
    await page.goto(`${STAFF}/practices`);
    await link(page, `People of ${practice.name}`).press('Enter');
    await button(page, `Send again or cancel: ${guest.name}`).press('Enter');
    await expectScreen(page, 'Change an invitation', mode);
    await button(page, 'Back to the people').press('Enter');
    await button(page, `Reset the sign-in: ${admin.name}`).press('Enter');
    await expectHeading(page, 'Reset the sign-in of a Practice Admin');
    await expectScreen(page, 'Reset the sign-in of a Practice Admin', mode);

    // The second person for an address that somebody of this practice was given.
    checkCompletely(practice, admin);
    const place = secret(`Called ${label} Rooms`);
    const digit = Object.keys(ABNS).indexOf(label);
    const entry = newOldPractice(practice, admin, place, `025550885${String(digit)}`);
    const address = `records.${label.replace(' ', '.')}@old.example`;
    newWaitingCall(practice, admin, entry, address);
    await page.goto(STAFF);
    await link(page, 'Addresses of Old Practices').press('Enter');
    const waiting = page.getByRole('listitem').filter({ hasText: place });
    await expect(waiting).toContainText(practice.name);
    await expectScreen(page, 'Addresses of Old Practices', mode);
    await waiting.getByRole('button', { name: /^Yes, such a page shows/ }).press('Enter');
    await expect(waiting.getByText("You can't undo this.")).toBeFocused();
    await expectAccessible(page);
    await waiting.getByRole('button', { name: /^Yes, confirm the address of/ }).press('Enter');
    await expect(page.getByText('The address is confirmed.')).toBeFocused();
    await expect(waiting).toContainText('Web page looked at by');
    await expect(waiting).toContainText(address);
    await expectAccessible(page);

    // What counts for every practice. sign-in.spec.ts changes some of it in Chrome.
    await expectEverySetting(page, () => page.goto(`${STAFF}/settings`));
    await button(page, 'Change: How long an invitation works').press('Enter');
    await expect(page.getByText('Nobody has changed this yet.')).toBeVisible();
    await expectScreen(page, 'Settings', mode);
    await field(page, 'New time in days').fill('0');
    await field(page, 'New time in days').press('Enter');
    await expect(page.getByText(/^Nothing was saved. Enter a whole number/)).toBeVisible();
    await expectAccessible(page);
    await page.goto(`${STAFF}/email-words`);
    await button(page, 'Change: Request to an Old Practice').press('Enter');
    await expect(page.getByText('Nobody has changed these words yet.')).toBeVisible();
    await expectScreen(page, 'Words of the emails', mode);
    await field(page, 'Subject').press('Enter');
    const preview = page.getByRole('region', { name: 'This is how the email looks' });
    await expect(preview).toBeFocused();
    await expect(preview.locator('strong')).toHaveText(
      'If you charge a fee, the patient pays it, not us.',
    );
    await expectAccessible(page);
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin decides about addresses in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await decideAddresses(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin decides about entries in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await decideEntries(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin helps practices in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await helpPractices(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin stops practices in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await stopPractices(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin adds an address of a public page in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(180_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await addAnAddress(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`the Super Admin finds what is stuck in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    await findWhatIsStuck(browser, page, mode, labelOf(project, mode));
    expect(mistakes).toEqual([]);
    await context.close();
  });

  test(`how the Super Admin signs in, in ${mode}`, async ({ browser }) => {
    test.setTimeout(480_000);
    const { context, page, mistakes } = await openAsSuperAdmin(browser, mode);
    // Neither browser has a device for passkeys here, so the list is an invented one, and only the
    // screens and their words are checked. e2e/passkeys.spec.ts uses real ones in Chrome.
    await context.route('**/api/staff/passkeys', (route) =>
      route.fulfill({ json: { complete: false, passkeys: [passkey('Laptop')] } }),
    );
    await page.goto(`${STAFF}/security`);
    await expect(page.getByText("Not used yet, so it doesn't count")).toBeVisible();
    await expectScreen(page, 'Account security', mode);
    await button(page, 'Add a passkey').press('Enter');
    await expectScreen(page, 'Add a passkey', mode);
    await button(page, 'Continue').press('Enter');
    await expect(page.getByText('Give the device a name.')).toBeVisible();
    await expectAccessible(page);
    await button(page, 'Back to account security').press('Enter');
    await button(page, 'Use it once: Laptop').press('Enter');
    await expectScreen(page, 'Use your new passkey', mode);
    await context.route('**/first-use/question', (route) =>
      route.fulfill({
        status: 409,
        contentType: 'application/problem+json',
        json: { code: 'list-changed' },
      }),
    );
    await button(page, 'Sign in with this passkey').press('Enter');
    await expect(page.getByText('Your passkeys changed meanwhile')).toBeVisible();
    await expectScreen(page, 'Account security', mode);
    await button(page, 'Remove: Laptop').press('Enter');
    await expectScreen(page, 'Remove a passkey', mode);

    // A browser that knows no passkeys.
    await context.clearCookies();
    await context.addInitScript(() => {
      Reflect.deleteProperty(window, 'PublicKeyCredential');
    });
    await page.goto(STAFF);
    await button(page, 'Sign in with a passkey').press('Enter');
    await expect(page.getByText("This browser or device can't use passkeys")).toBeVisible();
    await expectScreen(page, 'Sign in', mode);

    await page.goto(linkFor(SUPER_ADMIN, 'set-up'));
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectScreen(page, 'Set up your account', mode);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
