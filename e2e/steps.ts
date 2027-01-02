import { errors, expect, type BrowserContext, type Locator, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { appendFileSync, existsSync, readdirSync, readFileSync } from 'node:fs';
import { setting } from './apps';

export const STAFF = setting('FILESACROSS_STAFF_ORIGIN');
export const SUPER_ADMIN = 'robin.invented@clinic.example';

/** scripts/e2e.sh looks for these in the log of the server afterwards (Q-15). */
export function secret(text: string): string {
  appendFileSync(setting('FILESACROSS_KNOWN_SECRETS'), `${text}\n`);
  return text;
}

/** Changes what no screen can change. */
export function inDatabase(change: string) {
  const project = setting('FILESACROSS_COMPOSE_PROJECT');
  const psql = ['psql', '-qU', 'postgres', '-d', 'filesacross', '-c', change];
  execFileSync('docker', ['compose', '-p', project, 'exec', '-T', 'database', ...psql]);
}

/**
 * Another tab of this browser. WebKit sometimes gets the answer for it and then never asks for the scripts of the page
 * (requests.log showed that). So there, and only there, it is opened once more, before anything was looked at.
 */
export async function openTab(context: BrowserContext, address: string): Promise<Page> {
  const tab = await context.newPage();
  if (context.browser()?.browserType().name() !== 'webkit') {
    await tab.goto(address);
    return tab;
  }
  try {
    await tab.goto(address, { timeout: 30_000 });
    return tab;
  } catch (error) {
    if (!(error instanceof errors.TimeoutError)) {
      throw error;
    }
    console.warn('WebKit never finished another tab, so it is opened once more.');
  }
  await tab.close();
  const again = await context.newPage();
  await again.goto(address);
  return again;
}

/**
 * Opens a link as somebody who just followed it. Only the part after # differs, so without the
 * empty page between, the browser wouldn't load anything.
 *
 * On Linux, WebKit sometimes never goes on with such a load although our server answered it within
 * milliseconds. Only there, and only once, it is opened again. A link that was used up by the first
 * try still fails the test.
 */
export async function openAfresh(page: Page, address: string): Promise<void> {
  await page.goto('about:blank');
  if (page.context().browser()?.browserType().name() !== 'webkit') {
    await page.goto(address);
    return;
  }
  try {
    await page.goto(address, { timeout: 20_000 });
    return;
  } catch (error) {
    if (!(error instanceof errors.TimeoutError)) {
      throw error;
    }
    console.warn('WebKit never finished a page load, so the link is opened once more.');
  }
  await page.goto('about:blank');
  await page.goto(address);
}

/** One value that the database has now. */
export function fromDatabase(question: string): string {
  const project = setting('FILESACROSS_COMPOSE_PROJECT');
  const psql = ['psql', '-qXAtU', 'postgres', '-d', 'filesacross', '-c', question];
  return execFileSync('docker', ['compose', '-p', project, 'exec', '-T', 'database', ...psql], {
    encoding: 'utf8',
  }).trim();
}

/** What the pattern finds in an email to this address, once the server has written it. */
export async function inEmailTo(email: string, pattern: RegExp): Promise<string> {
  const folder = setting('FILESACROSS_EMAIL');
  let found = '';
  await expect
    .poll(
      () => {
        const files = existsSync(folder) ? readdirSync(folder) : [];
        found =
          files
            .filter((name) => name.endsWith('.txt'))
            .map((name) => readFileSync(`${folder}/${name}`, 'utf8'))
            .filter((text) => text.includes(`\nTo: ${email}\n`))
            .map((text) => pattern.exec(text)?.[1])
            .find((one) => one !== undefined) ?? '';
        return found;
      },
      { timeout: 20_000 },
    )
    .not.toBe('');
  return found;
}

export async function invitationFor(email: string): Promise<string> {
  const link = await inEmailTo(email, /^(http\S+\/join#\S+)$/m);
  secret(link.split('#')[1] ?? '');
  return link;
}

/** The link of a reset, which goes only to the person who was reset. */
export async function resetLinkFor(email: string): Promise<string> {
  const link = await inEmailTo(email, /^(http\S+\/reset#\S+)$/m);
  secret(link.split('#')[1] ?? '');
  return link;
}

export const expectHeading = (page: Page, text: string | RegExp) =>
  expect(page.getByRole('heading', { level: 1 })).toHaveText(text, { timeout: 10_000 });

/** Chrome writes down each answer that says no. Anything else would be a mistake. */
export function expectOnlyRefusals(complaints: string[]) {
  expect(
    complaints.filter((text) => !/^Failed to load resource: .* 4(01|03|09|22) /.test(text)),
  ).toEqual([]);
}

/** Runs the private command, as a person does in a terminal. */
export function newLink(...options: string[]): string {
  const jar = `${setting('FILESACROSS_SERVER')}/quarkus-run.jar`;
  const shown = execFileSync('java', ['-jar', jar, 'account', ...options], {
    input: `${secret(SUPER_ADMIN)}\n`,
    encoding: 'utf8',
  });
  const [link = '', token = ''] = /http\S+\/set-up#(\S+)/.exec(shown) ?? [];
  expect(link).toBe(`${STAFF}/set-up#${token}`);
  secret(token);
  return link;
}

/**
 * With the Tab key only, as somebody without a mouse.
 *
 * @param way with Shift it goes back
 */
export async function tabTo(page: Page, target: Locator, way: 'on' | 'back' = 'on') {
  // On a Mac, Safari leaves out buttons with Tab alone, as its users know it.
  const isSafari =
    page.context().browser()?.browserType().name() === 'webkit' && process.platform === 'darwin';
  await expect(async () => {
    await page.keyboard.press(`${isSafari ? 'Alt+' : ''}${way === 'back' ? 'Shift+' : ''}Tab`);
    await expect(target).toBeFocused({ timeout: 200 });
  }).toPass({ intervals: [50], timeout: 15_000 });
}
