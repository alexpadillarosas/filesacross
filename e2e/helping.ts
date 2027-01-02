import { expect, type Browser, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, open, type Mode } from './screens';
import { inDatabase, secret, STAFF } from './steps';

/** The bar is there with this practice, and in sight. */
async function expectBar(page: Page, name: string) {
  const bar = page.getByRole('region', { name: 'Acting in a practice' });
  await expect(bar.getByText(name, { exact: true })).toBeInViewport();
  await expect(bar.getByText('You act in this practice as FilesAcross support.')).toBeVisible();
  await expect(page).toHaveTitle(new RegExp(`, ${name} - FilesAcross$`));
}

/** At 200% zoom and on a phone, nothing is wider than the page, and the bar never hides the focus. */
async function expectUsableWhenNarrow(page: Page, name: string) {
  const size = page.viewportSize();
  for (const [width, height] of [
    [640, 400],
    [320, 568],
  ] as const) {
    await page.setViewportSize({ width, height });
    await expectBar(page, name);
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
    ).toBeLessThanOrEqual(0);
    await expectAccessible(page);
    // From the last one up, because the bar is above whatever the browser scrolls to then.
    const places = await page.locator('main').locator('a, button, input, select').all();
    for (const place of places.reverse()) {
      if (await place.isVisible()) {
        await place.focus();
        const what = (await place.getAttribute('id')) ?? (await place.textContent()) ?? '';
        await expect
          .poll(
            () =>
              place.evaluate((element) => {
                const end = document.querySelector('section')?.getBoundingClientRect().bottom ?? 0;
                return Math.round(end - element.getBoundingClientRect().top);
              }),
            { message: `${what} is under the bar`, timeout: 2000 },
          )
          .toBeLessThanOrEqual(0);
      }
    }
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/** On a phone the message of the bar is long, so then the bar moves away with the page. */
async function expectNothingHiddenByAMessage(page: Page) {
  const size = page.viewportSize();
  await page.setViewportSize({ width: 320, height: 568 });
  await page.route('**/api/staff/practice-help', (route) => route.abort('connectionrefused'));
  await button(page, 'Leave').press('Enter');
  const bar = page.getByRole('region', { name: 'Acting in a practice' });
  await expect(bar.getByRole('alert')).toBeFocused();
  await expect(bar.getByRole('alert')).toBeInViewport();
  await expectAccessible(page);
  await expect(bar).toHaveCSS('position', 'static');
  await page.unroute('**/api/staff/practice-help');
  if (size) {
    await page.setViewportSize(size);
  }
  await page.reload();
}

/**
 * The Super Admin helps two practices in two tabs, and a Practice Admin sees what was changed. Every
 * screen of it, with the bar on each. Chrome does it in sign-in.spec.ts and the others in
 * super-admin.spec.ts, because there is only one Super Admin.
 */
export async function helpPractices(browser: Browser, page: Page, mode: Mode, label: string) {
  const practice = newPractice(`Helped ${label} Clinic`);
  const other = newPractice(`Other ${label} Rooms`);
  const admin = newPerson(practice, `Rose ${label}`, 'PRACTICE_ADMIN');
  const staff = newPerson(practice, `Theo ${label}`, 'STAFF');
  checkCompletely(practice, admin);

  await page.goto(`${STAFF}/practices`);
  await button(page, `Act in this clinic: ${practice.name}`).press('Enter');
  await expectScreen(page, 'Home', mode);
  await expectBar(page, practice.name);
  await expect(link(page, 'Practices')).toHaveCount(0);
  await expect(link(page, 'All requests')).toHaveCount(0);
  await expect(link(page, 'Account security')).toHaveCount(0);
  await expectUsableWhenNarrow(page, practice.name);

  // Another tab of the same browser, for another practice.
  const second = await page.context().newPage();
  await second.emulateMedia({ colorScheme: mode });
  await second.goto(`${STAFF}/practices`);
  await expect(second.getByRole('region', { name: 'Acting in a practice' })).toHaveCount(0);
  await button(second, `Act in this clinic: ${other.name}`).press('Enter');
  await expectBar(second, other.name);
  await expectNothingHiddenByAMessage(second);
  await link(second, 'Times and limits').press('Enter');
  await button(second, 'Change: Time to undo sending').press('Enter');
  await field(second, 'New time in seconds').fill('20');

  // A mistake, and a change of a detail that was checked.
  await link(page, 'Practice settings').press('Enter');
  await expect(page.getByText('We have checked your practice.')).toBeVisible();
  await expectScreen(page, 'Practice settings', mode);
  await expectBar(page, practice.name);
  await field(page, 'Listed phone number').fill('12');
  await field(page, 'Listed phone number').press('Enter');
  await expect(field(page, 'Listed phone number')).toHaveAttribute('aria-invalid', 'true');
  await expectBar(page, practice.name);
  await expectAccessible(page);
  await expectUsableWhenNarrow(page, practice.name);
  await field(page, 'Listed phone number').fill(secret('02 5550 5678'));
  await field(page, 'Listed phone number').press('Enter');
  await expect(page.getByText('the listed phone number changed since')).toBeVisible();
  await expectBar(page, practice.name);
  await expectAccessible(page);

  await field(second, 'New time in seconds').press('Enter');
  await expect(second.getByText('Saved. The value is 20 seconds now.')).toBeFocused();
  await expectBar(second, other.name);
  await expectAccessible(second);
  await link(second, 'Back to Home').press('Enter');
  await link(second, 'Practice settings').press('Enter');
  await expect(field(second, 'Name of the practice')).toHaveValue(other.name);
  await expect(field(second, 'Listed phone number')).toHaveValue('');

  await link(page, 'Changes of the practice settings').press('Enter');
  const change = page
    .getByRole('listitem')
    .filter({ hasText: 'Listed phone number: from (02) 5550 1999 to (02) 5550 5678' });
  await expect(change).toContainText('by FilesAcross support');
  await expectScreen(page, 'Changes of the practice settings', mode);
  await expectBar(page, practice.name);
  await link(page, 'Back to the practice settings').press('Enter');
  await link(page, 'Back to Home').press('Enter');
  await link(page, 'Times and limits').press('Enter');
  await button(page, 'Change: Time to undo sending').press('Enter');
  await expect(page.getByText('Nobody has changed this yet.')).toBeVisible();
  await expectScreen(page, 'Times and limits', mode);
  await expectBar(page, practice.name);
  await link(page, 'Back to Home').press('Enter');

  // The accounts. A Practice Admin is only reset after a call to the number that was checked.
  await link(page, 'People').press('Enter');
  await expect(page.getByRole('listitem')).toHaveCount(2);
  await expectScreen(page, 'People', mode);
  await expectBar(page, practice.name);
  await button(page, `Change or remove: ${staff.name}`).press('Enter');
  await expectScreen(page, 'Change a person', mode);
  await expectBar(page, practice.name);
  await button(page, 'Remove from the practice').press('Enter');
  await expectScreen(page, 'Remove this person?', mode);
  await button(page, 'Remove this person').press('Enter');
  await expect(page.getByRole('listitem')).toHaveCount(1);
  await button(page, `Change or remove: ${admin.name}`).press('Enter');
  await button(page, 'Reset the sign-in').press('Enter');
  await expectScreen(page, 'Reset the sign-in of a Practice Admin', mode);
  await expectBar(page, practice.name);
  await expect(field(page, 'Number that you called')).toBeVisible();
  await expect(button(page, 'Reset the sign-in')).toHaveCount(0);
  await button(page, 'Back to the people').press('Enter');
  await link(page, 'Changes of the people').press('Enter');
  await expect(page.getByText('Somebody was removed from the practice.')).toBeVisible();
  await expectScreen(page, 'Changes of the people', mode);
  await expectBar(page, practice.name);

  // The practice sees the changes, but not that somebody was there.
  const theirs = await open(browser, mode);
  await signInAs(theirs.context, admin);
  await theirs.page.goto(`${STAFF}/practice/history`);
  await expect(
    theirs.page.getByRole('listitem').filter({ hasText: 'to (02) 5550 5678' }),
  ).toContainText('by FilesAcross support');
  await expectScreen(theirs.page, 'Changes of the practice settings', mode);
  await theirs.page.goto(`${STAFF}/people/history`);
  await expect(theirs.page.getByRole('listitem')).toHaveCount(1);
  await expect(theirs.page.getByRole('listitem')).toContainText('by FilesAcross support');
  await expect(theirs.page.getByRole('region', { name: 'Acting in a practice' })).toHaveCount(0);
  expect(theirs.mistakes).toEqual([]);
  await theirs.context.close();

  // "Leave" in one tab leaves the other one as it is.
  await button(page, 'Leave').press('Enter');
  await expectScreen(page, 'Practices', mode);
  await expect(page.getByRole('region', { name: 'Acting in a practice' })).toHaveCount(0);
  await page.goBack();
  await expect(page.getByRole('region', { name: 'Acting in a practice' })).toHaveCount(0);
  await second.reload();
  await expectScreen(second, 'Practice settings', mode);
  await expectBar(second, other.name);

  // And this one ends by itself.
  inDatabase(
    `UPDATE core.practice_help SET ends_at = greatest(started_at, now()) WHERE helped_practice_id = '${other.id}'`,
  );
  await second.reload();
  await expectScreen(second, "You don't act in the practice any more", mode);
  await expect(second.getByText(`Acting in ${other.name} has ended`)).toBeVisible();
  await button(second, 'Go on to the practices').press('Enter');
  await expectScreen(second, 'Practices', mode);
  await second.close();

  // What only the Super Admin sees.
  await page.goto(STAFF);
  await link(page, 'Acting in practices').press('Enter');
  const visits = page.getByRole('listitem').filter({ hasText: practice.name });
  await expect(visits.filter({ hasText: 'Began to act in the practice' })).toHaveCount(1);
  await expect(visits.filter({ hasText: 'Left the practice' })).toHaveCount(1);
  await expect(visits.filter({ hasText: 'Looked at: People' })).toHaveCount(1);
  await expectScreen(page, 'Acting in practices', mode);
  await link(page, 'Back to Home').press('Enter');
  await expectScreen(page, 'Home', mode);
}
