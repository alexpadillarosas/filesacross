import { expect, type Browser, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { expectAccessible, setting } from './apps';
import { checkCompletely, newPerson, newPractice, type Practice } from './people';
import { button, expectScreen, field, link, open, type Mode } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';

export const VISITOR = setting('FILESACROSS_VISITOR_ORIGIN');
export const START = `${VISITOR.replace('https://', '')}/p/`;
export const NONE = "This page isn't available";

/** The page of a practice is on, as after the press of its Practice Admin. */
export function newPublicPage(practice: Practice, address: string) {
  const page = randomUUID();
  inDatabase(
    'INSERT INTO core.public_page (id, practice_id, is_on, switched_at)' +
      ` VALUES ('${page}', '${practice.id}', true, now());` +
      ' INSERT INTO core.public_page_address (address, practice_id, page_id, added_at)' +
      ` VALUES ('${secret(address)}', '${practice.id}', '${page}', now())`,
  );
}

/** Nobody can give an address back, so its question comes first, with the whole address. */
export async function takeForGood(page: Page, address: string, yes: string) {
  await expect(page.getByText('Take this address for good?')).toBeFocused();
  await expect(page.getByText(START + address, { exact: true })).toBeVisible();
  await button(page, yes).press('Enter');
}

/** On a phone and at a zoom of 200%, nothing is wider than the page. */
export async function expectUsableWhenNarrow(page: Page) {
  const size = page.viewportSize();
  for (const width of [640, 320]) {
    await page.setViewportSize({ width, height: 568 });
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
    ).toBeLessThanOrEqual(0);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/**
 * The Super Admin gives a public page another address, and both lead to it. Chrome does it in
 * sign-in.spec.ts and the others in super-admin.spec.ts, because there is only one Super Admin.
 */
export async function addAnAddress(browser: Browser, page: Page, mode: Mode, label: string) {
  const practice = newPractice(`Renamed ${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Hale ${label}`, 'PRACTICE_ADMIN'));
  const ending = label.replaceAll(' ', '-');
  const [old, renamed] = [`older-${ending}`, secret(`renamed-${ending}`)];

  // The practice chooses the first one.
  await page.goto(`${STAFF}/practices`);
  await link(page, `Public page of ${practice.name}`).press('Enter');
  await expect(page.getByText('The practice has never switched its page on.')).toBeVisible();
  await expect(field(page, 'Address of the page')).toHaveCount(0);
  await expectScreen(page, 'Public page of a practice', mode);
  newPublicPage(practice, old);
  await page.reload();
  await expect(page.getByText('The page is on.')).toBeVisible();

  await field(page, 'Address of the page').fill(old);
  await field(page, 'Address of the page').press('Enter');
  await expectAccessible(page);
  await takeForGood(page, old, 'Yes, add it');
  await expect(page.getByText(`${old} leads to the page now.`)).toBeFocused();
  await expect(page.getByRole('listitem')).toHaveCount(1);
  // Without its hyphens it opens the page already.
  const alike = old.replaceAll('-', '');
  await field(page, 'Address of the page').fill(alike);
  await field(page, 'Address of the page').press('Enter');
  await takeForGood(page, alike, 'Yes, add it');
  await expect(page.getByText(/^Nothing was added\. This address opens the page/)).toBeFocused();
  await expect(page.getByRole('listitem')).toHaveCount(1);
  await field(page, 'Address of the page').fill('log-in');
  await field(page, 'Address of the page').press('Enter');
  await takeForGood(page, 'log-in', 'Yes, add it');
  await expect(field(page, 'Address of the page')).toHaveAttribute('aria-invalid', 'true');
  await expect(page.getByText(/^This address can't be used\. You could take /)).toBeVisible();
  await expectAccessible(page);
  await field(page, 'Address of the page').fill(renamed);
  await button(page, 'Add the address').press('Enter');
  await takeForGood(page, renamed, 'Yes, add it');
  await expect(page.getByText(`${renamed} leads to the page now.`)).toBeFocused();
  await expect(page.getByRole('listitem')).toHaveCount(2);
  await expect(page.getByRole('listitem').first()).toContainText(/Added by FilesAcross, /);
  await expectScreen(page, 'Public page of a practice', mode);
  await expectUsableWhenNarrow(page);

  const visitor = await open(browser, mode);
  for (const address of [old, alike, renamed]) {
    await visitor.page.goto(`${VISITOR}/p/${address}`);
    await expectHeading(visitor.page, practice.name);
  }
  expect(visitor.mistakes).toEqual([]);
  await visitor.context.close();
  await link(page, 'Back to the practices').press('Enter');
  await expectHeading(page, 'Practices');
}
