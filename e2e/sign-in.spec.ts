import { expect, test, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { expectAccessible, setting } from './apps';
import { codeOf, untilCodeLasts } from './authenticator';

const STAFF = setting('FILESACROSS_STAFF_ORIGIN');
const EMAIL = 'robin.invented@clinic.example';

/** scripts/e2e.sh looks for these in the log of the server afterwards (Q-15). */
function secret(text: string): string {
  appendFileSync(setting('FILESACROSS_KNOWN_SECRETS'), `${text}\n`);
  return text;
}

/** Runs the private command, as a person does in a terminal. */
function newLink(...options: string[]): string {
  const jar = `${setting('FILESACROSS_SERVER')}/quarkus-run.jar`;
  const shown = execFileSync('java', ['-jar', jar, 'account', ...options], {
    input: `${secret(EMAIL)}\n`,
    encoding: 'utf8',
  });
  const [link = '', token = ''] = /http\S+\/set-up#(\S+)/.exec(shown) ?? [];
  expect(link).toBe(`${STAFF}/set-up#${token}`);
  secret(token);
  return link;
}

/** Moves with the Tab key only, as a person without a mouse. */
async function tabTo(page: Page, role: 'textbox' | 'button', name: string) {
  const wanted = page.getByRole(role, { name, exact: true });
  for (let i = 0; i < 12; i++) {
    await page.keyboard.press('Tab');
    if (await wanted.evaluate((element) => element === document.activeElement)) {
      return;
    }
  }
  throw new Error(`The Tab key doesn't reach "${name}"`);
}
async function fill(page: Page, name: string, text: string) {
  await tabTo(page, 'textbox', name);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(text);
}
const expectHeading = (page: Page, text: string) =>
  expect(page.getByRole('heading', { level: 1 })).toHaveText(text, { timeout: 10_000 });

async function signIn(page: Page, password: string, code: string) {
  await fill(page, 'Email address', EMAIL);
  await fill(page, 'Password', password);
  await fill(page, '6-digit code', secret(code));
  await page.keyboard.press('Enter');
}

// One after the other, because there is only one Super Admin.
test.describe.configure({ mode: 'serial' });
let usedLink = '';

for (const [colorScheme, option] of [
  ['light', []],
  ['dark', ['--reset']],
] as const) {
  test(`set-up, sign-in and sign-out by keyboard in ${colorScheme}`, async ({ page, context }) => {
    test.setTimeout(90_000);
    const complaints: string[] = [];
    page.on('console', (message) => complaints.push(message.text()));
    page.on('pageerror', (error) => complaints.push(error.message));
    await page.emulateMedia({ colorScheme });
    const password = secret(`an invented ${colorScheme} password`);

    const link = newLink(...option);
    await page.goto(link);
    await expect(page.getByText(`For ${EMAIL}`)).toBeVisible();
    expect(page.url()).toBe(`${STAFF}/set-up`);
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectAccessible(page);
    const key = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    expect(key).toMatch(/^[A-Z2-7]{32}$/);

    // The code from before, so that the current one is still unused for the sign-in.
    await untilCodeLasts();
    await fill(page, 'New password', 'too short');
    await fill(page, '6-digit code', secret(codeOf(key, 1)));
    await page.keyboard.press('Enter');
    await expect(page.getByRole('alert')).toContainText('too short');
    await expectAccessible(page);
    await fill(page, 'New password', password);
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Your account is ready');
    usedLink = link;
    await expectAccessible(page);
    await tabTo(page, 'button', 'Go to sign in');
    await page.keyboard.press('Enter');

    await expectHeading(page, 'Sign in');
    await expectAccessible(page);
    await signIn(page, secret('another invented password'), codeOf(key));
    await expect(page.getByRole('alert')).toContainText("can't be used to sign in");
    await expectAccessible(page);
    await signIn(page, password, codeOf(key));
    await expectHeading(page, 'Home');
    await expectAccessible(page);

    // Another tab has the same session, and the cookie is out of reach for scripts.
    const second = await context.newPage();
    await second.goto(STAFF);
    await expectHeading(second, 'Home');
    expect(await page.evaluate(() => document.cookie)).toBe('');
    const [cookie] = await context.cookies();
    expect(cookie).toMatchObject({
      name: '__Host-session',
      httpOnly: true,
      secure: true,
      sameSite: 'Strict',
      expires: -1,
    });
    secret(cookie?.value ?? '');

    // One more page in the history, so that the Back button has somewhere to go.
    await page.goto(`${STAFF}/set-up`);
    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await tabTo(page, 'button', 'Sign out');
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Sign in');
    await expectHeading(second, 'Sign in');
    expect(await context.cookies()).toEqual([]);

    // None of the ways back shows a signed-in screen.
    for (let i = 0; i < 2; i++) {
      await page.goBack();
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(/./);
      await expect(page.getByRole('button', { name: 'Sign out' })).toHaveCount(0);
    }
    // The old cookie opens nothing.
    if (cookie) {
      await context.addCookies([cookie]);
    }
    await second.goto(STAFF);
    await expectHeading(second, 'Sign in');

    // Chrome writes down each answer that says no. Anything else would be a mistake.
    expect(
      complaints.filter((text) => !/^Failed to load resource: .* 4(01|03|22) /.test(text)),
    ).toEqual([]);
  });
}

test('a link that was used shows why it does not work', async ({ page }) => {
  expect(usedLink).not.toBe('');
  await page.goto(usedLink);

  await expect(page.getByRole('status')).toContainText("This link can't be used");
  await expectAccessible(page);
});
