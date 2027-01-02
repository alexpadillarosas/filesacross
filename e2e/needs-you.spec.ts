/** Everything that waits for somebody, and whom to phone with which words (Story 5.6). */
import { expect, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import {
  checkCompletely,
  newOldPractice,
  newPerson,
  newPractice,
  newWaitingCall,
  signInAs,
} from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF, tabTo } from './steps';
import { newSent } from './uploads';
import { test } from './test';

const tasks = (page: Page) => page.locator('[data-task]');
/** As somebody in Sydney writes it. */
const inDays = (days: number) =>
  new Intl.DateTimeFormat('en-AU', { timeZone: 'Australia/Sydney' }).format(
    Date.now() + days * 86_400_000,
  );

/** At 200% of a small screen and at the width of a phone, in usual and in stronger colours. */
async function expectFits(page: Page) {
  const size = page.viewportSize() ?? { width: 1280, height: 720 };
  for (const width of [1366, 900, 640, 320]) {
    await page.setViewportSize({ width, height: 700 });
    const whole = await page.evaluate(() => document.documentElement.scrollWidth);
    expect(whole, String(width)).toBeLessThanOrEqual(width);
    await expectAccessible(page);
  }
  await page.emulateMedia({ contrast: 'more' });
  await expectAccessible(page);
  await page.emulateMedia({ contrast: null });
  await page.setViewportSize(size);
}

for (const mode of MODES) {
  test(`somebody sees what needs them, phones, and it is done in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const place = ['running', 'firefox', 'webkit'].indexOf(project.name) * 2 + MODES.indexOf(mode);
    const practice = newPractice(`Waits ${label} Clinic`);
    const admin = newPerson(practice, `Uma Waits ${label}`, 'PRACTICE_ADMIN');
    const staff = newPerson(practice, `Tod Waits ${label}`, 'STAFF');
    checkCompletely(practice, admin);
    const helpless = await newSent(browser, practice.id, staff, `Helpless ${label}`, {
      patient: `Lina Helpless ${label}`,
    });
    const told = await newSent(browser, practice.id, staff, `Telling ${label}`, {
      patient: `Omar Telling ${label}`,
      isUrgent: true,
    });
    const phone = secret('0491 570 159');
    secret('0491570159');
    inDatabase(
      // No email is stored for them, so at Sent both would be a call to the Old Practice, too.
      `UPDATE transfers.request SET status = 'OPENED' WHERE id IN ('${helpless.request}',` +
        ` '${told.request}'); UPDATE transfers.request SET status = 'CANNOT_UPLOAD'` +
        ` WHERE id = '${helpless.request}'; SET session_replication_role = replica;` +
        ` UPDATE transfers.signing_pack SET patient_phone = '0491570159', patient_email = NULL` +
        ` WHERE id = '${told.pack}'; INSERT INTO transfers.patient_call (id, practice_id,` +
        ` request_id, about, made_at) VALUES (gen_random_uuid(), '${practice.id}',` +
        ` '${told.request}', 'ARRIVED', now())`,
    );
    const entry = newOldPractice(
      practice,
      admin,
      `Antechinus Waits ${label}`,
      `025550668${String(place)}`,
    );
    newWaitingCall(practice, admin, entry, `antechinus.${String(place)}@old.example`);

    const { context, page, mistakes } = await open(browser, mode);
    await signInAs(context, staff);
    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await link(page, 'Needs you').press('Enter');
    await expect(tasks(page)).toHaveCount(3);
    await expectScreen(page, 'Needs you', mode);
    await expect(tasks(page).first()).toContainText(told.patient);
    await expect(tasks(page).first()).toContainText('Urgent');
    await expect(tasks(page).first()).toContainText(phone);
    await expectFits(page);

    await test.step('without names', async () => {
      await button(page, 'Hide names').press('Enter');
      await expect(page.getByText(told.reference)).toBeVisible();
      const html = await page.evaluate(() => document.documentElement.outerHTML);
      expect(html).not.toMatch(/Omar|Lina|0491 ?570 ?159/);
      await expectAccessible(page);
      await button(page, 'Hide names').press('Enter');
      await expect(page.getByText(told.patient).first()).toBeVisible();
    });

    await test.step('an Old Practice is phoned another day', async () => {
      await link(page, 'Needs a call (2)').press('Enter');
      await expect(tasks(page)).toHaveCount(2);
      const call = link(page, `Phone ${helpless.oldPractice}`);
      await tabTo(page, call);
      await page.keyboard.press('Enter');
      await expectHeading(page, 'Request');
      await expect(page.getByRole('heading', { name: 'What to do' })).toBeFocused();
      const todo = page.getByRole('region', { name: 'What to do' });
      await expect(todo).toContainText(`about our request ${helpless.reference}`);
      await expect(todo).not.toContainText('Lina');
      await expectScreen(page, 'Request', mode);

      await button(page, 'Call again on another day').press('Enter');
      const day = field(page, 'Call again on');
      await expect(day).toBeFocused();
      await day.fill(inDays(-1));
      await page.keyboard.press('Enter');
      await expect(page.getByText('This day is too early.')).toBeVisible();
      await expectFits(page);
      await day.fill(inDays(3));
      await page.keyboard.press('Enter');
      await expect(page.getByText('The day is saved.')).toBeFocused();
      await expect(button(page, 'Choose another day')).toBeVisible();
      await expectAccessible(page);

      await link(page, 'Needs you').press('Enter');
      await expectHeading(page, 'Needs you');
      await expect(link(page, 'Needs a call (1)')).toHaveAttribute('aria-current', 'page');
      await expect(tasks(page)).toHaveCount(1);
    });

    await test.step('a Patient is told', async () => {
      await link(page, `Phone ${told.patient}`).press('Enter');
      await expectHeading(page, 'Request');
      await button(page, 'Done, I told them').press('Enter');
      await expect(page.getByText('Did you tell them all of this?')).toBeFocused();
      await expectFits(page);
      await button(page, 'Yes, I told them').press('Enter');
      await expect(
        page.getByText('Saved. The History says who told them, and when.'),
      ).toBeFocused();
      await expectAccessible(page);
      await link(page, 'Needs you').press('Enter');
      await expect(page.getByText('Nobody to call today.')).toBeVisible();
      await expectScreen(page, 'Needs you', mode);
    });

    await test.step('before somebody ends a Request, they read how the Patient hears of it', async () => {
      await page.goto(`${STAFF}/requests/${helpless.request}`);
      await button(page, 'Withdraw it, because the patient changed their mind').press('Enter');
      await expect(
        page.getByText('We email the patient that the request was withdrawn.'),
      ).toBeVisible();
      await expectFits(page);
      await button(page, 'Keep it as it is').press('Enter');

      await page.goto(`${STAFF}/requests/${told.request}`);
      await button(page, 'Close it for another reason').press('Enter');
      await expect(
        page.getByText('"Needs you" asks somebody at your practice to phone the patient.'),
      ).toBeVisible();
      await expectFits(page);
      await page.getByRole('combobox', { name: 'Reason' }).selectOption({ index: 1 });
      await button(page, 'Close this Request').press('Enter');
      await expect(page.getByText('The Request is closed.')).toBeFocused();
      const todo = page.getByRole('region', { name: 'What to do' });
      await expect(todo).toContainText('There is a problem with your request for records.');
      await expect(todo).toContainText('Only for you: the status of this Request is');
      await expect(todo).not.toContainText(told.oldPractice);
      await expectScreen(page, 'Request', mode);
      await expectFits(page);
      await link(page, 'Needs you').press('Enter');
      await link(page, `Phone ${told.patient}`).press('Enter');
      await button(page, 'Done, I told them').press('Enter');
      await button(page, 'Yes, I told them').press('Enter');
      await expect(
        page.getByText('Saved. The History says who told them, and when.'),
      ).toBeFocused();
      await link(page, 'Needs you').press('Enter');
    });

    await test.step('an address is checked by a second person', async () => {
      await link(page, 'Everything (1)').press('Enter');
      await link(page, 'Check the address').press('Enter');
      // The one Old Practice with the decision about its address, not the search.
      await expectHeading(page, 'Old Practice');
      await expect(
        page.getByRole('heading', { name: `belong to Antechinus Waits ${label} in Dubbo?` }),
      ).toBeVisible();
      await expect(page.getByRole('button', { name: /^Yes, such a page shows/ })).toBeVisible();
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}
