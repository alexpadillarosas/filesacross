import { expect, test } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { APPS, PROBLEM, RUNNING } from './apps';

function database(...command: string[]) {
  const project = process.env.FILESACROSS_COMPOSE_PROJECT;
  if (!project) {
    throw new Error('FILESACROSS_COMPOSE_PROJECT is missing. Run scripts/e2e.sh');
  }
  execFileSync('docker', ['compose', '-p', project, ...command], { stdio: 'ignore' });
}

test('both pages notice that the database stopped, and that it is back', async ({ browser }) => {
  test.setTimeout(90_000);
  const pages = await Promise.all(
    APPS.map(async ({ address }) => {
      const page = await browser.newPage();
      await page.goto(address);
      return page;
    }),
  );
  const expectAll = (words: string) =>
    Promise.all(
      pages.map((page) => expect(page.getByRole('status')).toHaveText(words, { timeout: 10_000 })),
    );

  await expectAll(RUNNING);
  database('stop', '--timeout', '5', 'database');
  await expectAll(PROBLEM);
  // Still a problem on a page that is opened now.
  await Promise.all(pages.map((page) => page.reload()));
  await expectAll(PROBLEM);

  database('up', '--detach', '--wait', 'database');
  await expectAll(RUNNING);
});
