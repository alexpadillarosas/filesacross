import { expect, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { APPS, PROBLEM } from './apps';
import { test } from './test';

function database(...command: string[]) {
  const project = process.env.FILESACROSS_COMPOSE_PROJECT;
  if (!project) {
    throw new Error('FILESACROSS_COMPOSE_PROJECT is missing. Run scripts/e2e.sh');
  }
  execFileSync('docker', ['compose', '-p', project, ...command], { stdio: 'ignore' });
}

/** The status alone is empty in staff-app, so it would prove nothing on an empty page. */
const expectHeadings = (pages: Page[]) =>
  Promise.all(
    pages.map((page, i) =>
      expect(page.getByRole('heading', { level: 1 })).toHaveText(APPS[i]?.heading ?? '?'),
    ),
  );

test('both pages notice that the database stopped, and that it is back', async ({ browser }) => {
  test.setTimeout(90_000);
  const pages = await Promise.all(
    APPS.map(async ({ address }) => {
      const page = await browser.newPage();
      await page.goto(address);
      return page;
    }),
  );
  const expectAll = (words: (app: (typeof APPS)[number]) => string) =>
    Promise.all(
      pages.map((page, i) => {
        const app = APPS[i];
        if (!app) {
          throw new Error('There are more pages than apps');
        }
        return expect(page.getByRole('status')).toHaveText(words(app), { timeout: 10_000 });
      }),
    );
  const running = () => Promise.all([expectHeadings(pages), expectAll((app) => app.running)]);
  const problem = () => expectAll(() => PROBLEM);

  await running();
  database('stop', '--timeout', '5', 'database');
  await problem();
  // Still a problem on a page that is opened now.
  await Promise.all(pages.map((page) => page.reload()));
  await problem();

  database('up', '--detach', '--wait', 'database');
  await running();
});
