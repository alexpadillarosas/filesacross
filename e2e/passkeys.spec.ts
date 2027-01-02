import { expect, type CDPSession, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { codeOf, untilCodeLasts } from './authenticator';
import { button, expectScreen, field, link, MODES } from './screens';
import { expectHeading, inDatabase, newLink, secret, SUPER_ADMIN } from './steps';
import { test } from './test';

/** Runs alone, after everything that needs the password of the only Super Admin (scripts/e2e.sh). */

/** A passkey as Chrome's test tools give it, and take it again. */
interface KeptPasskey {
  credentialId: string;
  isResidentCredential: boolean;
  rpId?: string;
  privateKey: string;
  userHandle?: string;
  signCount: number;
}

/**
 * Devices of Chrome's own test tools, which make real passkeys. Only the one at hand is connected,
 * and the others keep theirs until they are taken again.
 */
class Devices {
  private readonly kept: KeptPasskey[][] = [];
  private atHand: { number: number; id: string } | undefined;

  private constructor(private readonly chrome: CDPSession) {}

  static async beside(page: Page): Promise<Devices> {
    const chrome = await page.context().newCDPSession(page);
    await chrome.send('WebAuthn.enable');
    return new Devices(chrome);
  }

  /** A new one, at hand from now on. Gives its number. */
  async add(): Promise<number> {
    const number = this.kept.push([]) - 1;
    await this.take(number);
    return number;
  }

  async take(number: number) {
    if (this.atHand) {
      const authenticatorId = this.atHand.id;
      const { credentials } = await this.chrome.send('WebAuthn.getCredentials', {
        authenticatorId,
      });
      this.kept[this.atHand.number] = credentials;
      await this.chrome.send('WebAuthn.removeVirtualAuthenticator', { authenticatorId });
    }
    const { authenticatorId } = await this.chrome.send('WebAuthn.addVirtualAuthenticator', {
      options: {
        ...{ protocol: 'ctap2', transport: 'internal', hasResidentKey: true },
        ...{ hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true },
      },
    });
    for (const credential of this.kept[number] ?? []) {
      await this.chrome.send('WebAuthn.addCredential', { authenticatorId, credential });
    }
    this.atHand = { number, id: authenticatorId };
  }

  /** Whether the finger, the face or the PIN is the right one. */
  async recognises(isUserVerified: boolean) {
    const authenticatorId = this.atHand?.id ?? '';
    await this.chrome.send('WebAuthn.setUserVerified', { authenticatorId, isUserVerified });
  }
}

/** Light and dark, each with axe. */
async function look(page: Page, title: string) {
  for (const mode of MODES) {
    await page.emulateMedia({ colorScheme: mode });
    await expectScreen(page, title, mode);
  }
}

/** The app shows a new code only every 30 seconds, and this test doesn't wait for it. */
const forgetUsedCode = () => {
  inDatabase(
    'UPDATE core.person SET authenticator_last_step = authenticator_last_step - 3' +
      " WHERE role = 'SUPER_ADMIN'",
  );
};

test('the Super Admin changes to passkeys, replaces one, and loses both', async ({ page }) => {
  test.setTimeout(240_000);
  const mistakes: string[] = [];
  page.on('pageerror', (error) => mistakes.push(error.message));
  const devices = await Devices.beside(page);
  const password = secret('a new invented password');

  await page.goto(newLink('--reset'));
  await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
  const key = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
  await untilCodeLasts();
  await field(page, 'New password').fill(password);
  await field(page, '6-digit code').fill(secret(codeOf(key)));
  await field(page, '6-digit code').press('Enter');
  await button(page, 'Show my codes').press('Enter');
  await expect(page.getByRole('listitem')).toHaveCount(10);
  for (const code of await page.getByRole('listitem').allInnerTexts()) {
    secret(code);
  }
  await page.getByRole('checkbox').check();
  await button(page, 'Continue').press('Enter');
  await expectHeading(page, 'Home');

  const typePassword = async () => {
    forgetUsedCode();
    await untilCodeLasts();
    await field(page, 'Password').fill(password);
    await field(page, '6-digit code').fill(secret(codeOf(key)));
  };

  // The first one. A finger that isn't recognised makes nothing.
  await link(page, 'Account security').press('Enter');
  await expect(button(page, 'Change my password')).toBeVisible();
  await look(page, 'Account security');
  await button(page, 'Add a passkey').press('Enter');
  await look(page, 'Add a passkey');
  await field(page, 'Name of the device').fill('Laptop');
  await typePassword();
  await button(page, 'Continue').press('Enter');
  await button(page, 'Change the name').press('Enter');
  await expect(field(page, 'Password')).toHaveCount(0);
  await look(page, 'Add a passkey');
  await button(page, 'Continue').press('Enter');
  const laptop = await devices.add();
  await devices.recognises(false);
  await button(page, 'Make the passkey').press('Enter');
  await expect(page.getByRole('alert')).toContainText('No passkey was used or made');
  await look(page, 'Add a passkey');
  await devices.recognises(true);
  await button(page, 'Make the passkey').press('Enter');
  await look(page, 'Use your new passkey');
  await expect(page.getByText("it can't be undone")).toHaveCount(0);
  await button(page, 'Sign in with this passkey').press('Enter');
  await expect(page.getByRole('status')).toHaveText(
    'The passkey works, and it counts from now on.',
  );
  await expect(button(page, 'Change my password')).toBeVisible();
  await expectAccessible(page);

  // The same device can't be the second one too.
  await button(page, 'Add a passkey').press('Enter');
  await field(page, 'Name of the device').fill('Phone');
  await typePassword();
  await button(page, 'Continue').press('Enter');
  await button(page, 'Make the passkey').press('Enter');
  await expect(page.getByRole('alert')).toContainText('This device already has a passkey');
  await devices.add();
  await button(page, 'Make the passkey').press('Enter');
  await expectHeading(page, 'Use your new passkey');
  await expect(page.getByText("it can't be undone")).toBeVisible();
  await look(page, 'Use your new passkey');
  await button(page, 'Sign in with this passkey').press('Enter');
  await expect(page.getByRole('status')).toContainText('only your two passkeys let you in');
  await expect(button(page, 'Change my password')).toHaveCount(0);
  await expect(page.getByRole('button', { name: /^Remove:/ })).toHaveCount(0);
  await look(page, 'Account security');

  // Only a passkey signs in now.
  await link(page, 'Back to Home').press('Enter');
  await button(page, 'Sign out').press('Enter');
  await expectHeading(page, 'Sign in');
  await field(page, 'Email address').fill(SUPER_ADMIN);
  await field(page, 'Password').fill(password);
  await field(page, '6-digit code').fill(secret(codeOf(key)));
  await field(page, '6-digit code').press('Enter');
  await expect(page.getByRole('alert')).toContainText("can't be used to sign in");
  await devices.recognises(false);
  await button(page, 'Sign in with a passkey').press('Enter');
  await expect(page.getByRole('alert')).toContainText('No passkey was used or made');
  await look(page, 'Sign in');
  await devices.recognises(true);
  await button(page, 'Sign in with a passkey').press('Enter');
  await expectHeading(page, 'Home');

  // Another laptop takes the place of the first one.
  await link(page, 'Account security').press('Enter');
  await button(page, 'Add a passkey').press('Enter');
  await field(page, 'Name of the device').fill('New laptop');
  await button(page, 'Continue').press('Enter');
  await expect(button(page, 'Make the passkey')).toBeVisible();
  await devices.add();
  await button(page, 'Make the passkey').press('Enter');
  await button(page, 'Sign in with this passkey').press('Enter');
  await expect(page.getByRole('status')).toHaveText(
    'The passkey works, and it counts from now on.',
  );
  await button(page, 'Remove: Laptop').press('Enter');
  await look(page, 'Remove a passkey');
  await button(page, 'Remove this passkey').press('Enter');
  await expect(page.getByRole('status')).toContainText('The passkey is removed');
  await expect(page.getByRole('listitem')).toHaveCount(2);
  await devices.take(laptop);
  await link(page, 'Back to Home').press('Enter');
  await button(page, 'Sign out').press('Enter');
  await button(page, 'Sign in with a passkey').press('Enter');
  await expect(page.getByRole('alert')).toContainText("That couldn't be accepted");

  // Both are lost.
  await page.goto(newLink('--reset'));
  await expect(page.getByRole('heading', { name: 'Passkey 1 of 2' })).toBeVisible();
  await look(page, 'Set up your account');
  for (const [name, next] of [
    ['Third laptop', 'Passkey 2 of 2'],
    ['Third phone', 'Home'],
  ] as const) {
    await devices.add();
    await field(page, 'Name of the device').fill(name);
    await button(page, 'Continue').press('Enter');
    await expectAccessible(page);
    await button(page, 'Make the passkey').press('Enter');
    await expect(button(page, 'Sign in with this passkey')).toBeVisible();
    await devices.recognises(false);
    await button(page, 'Sign in with this passkey').press('Enter');
    await expect(button(page, 'Start from the beginning')).toBeVisible();
    await expectAccessible(page);
    await devices.recognises(true);
    await button(page, 'Sign in with this passkey').press('Enter');
    // The device stays at hand until it has answered.
    await expect(page.getByRole('heading', { name: next })).toBeVisible();
  }
  await link(page, 'Account security').press('Enter');
  await expect(page.getByRole('listitem')).toHaveCount(2);
  expect(mistakes).toEqual([]);
});
