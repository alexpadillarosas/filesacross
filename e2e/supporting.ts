import { expect, type Browser, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { newPerson, newPractice } from './people';
import { button, expectScreen, field, link, type Mode } from './screens';
import { expectHeading, fromDatabase, inDatabase, STAFF, tabTo } from './steps';
import { newSent } from './uploads';

const OPEN = 'Open the Request';
const TO_SUPPORT = 'Back to Support';

const openings = (request: string) =>
  fromDatabase(
    `SELECT count(*) FROM core.history WHERE type = 'SUPPORT_REQUEST_OPENED' AND subject_id = '${request}'`,
  );

/** The email with the link was written so many days ago, and came back. */
function emailCameBack(practice: string, request: string, grant: string, days: number) {
  inDatabase(
    'SET session_replication_role = replica;' +
      ' INSERT INTO core.email (id, practice_id, template, about_id, grant_id, state, report,' +
      ` message_id, valid_until, due_at) VALUES (uuidv7(interval '-${String(days)} days'),` +
      ` '${practice}', 'REQUEST', '${request}', '${grant}', 'SENT', 'RETURNED', gen_random_uuid(),` +
      ' now(), now())',
  );
}

/** On a phone, at a zoom of 200%, and with text of twice the size, nothing is wider than the page. */
async function expectUsableWhenNarrow(page: Page) {
  const size = page.viewportSize();
  for (const [width, text] of [
    [640, ''],
    [320, ''],
    [1280, '200%'],
  ] as const) {
    await page.setViewportSize({ width, height: 700 });
    await page.evaluate((fontSize) => {
      document.documentElement.style.fontSize = fontSize;
    }, text);
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
    ).toBeLessThanOrEqual(0);
    await expectAccessible(page);
  }
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '';
  });
  if (size) {
    await page.setViewportSize(size);
  }
}

/**
 * The Super Admin finds out why a Request is stuck, and each opening is in the log. Chrome does it in
 * sign-in.spec.ts and the others in super-admin.spec.ts, because there is only one Super Admin.
 */
export async function findWhatIsStuck(browser: Browser, page: Page, mode: Mode, label: string) {
  const practice = newPractice(`Puzzled ${label} Clinic`);
  const other = newPractice(`Baffled ${label} Rooms`);
  const staff = newPerson(practice, `Ilse ${label}`, 'STAFF');
  const sent = await newSent(browser, practice.id, staff, `Stuck ${label}`);
  const later = await newSent(
    browser,
    other.id,
    newPerson(other, `Joss ${label}`, 'STAFF'),
    `Lodged ${label}`,
  );
  emailCameBack(practice.id, sent.request, sent.grant, 30);
  emailCameBack(other.id, later.request, later.grant, 20);
  const row = page.getByRole('listitem').filter({ hasText: practice.name });
  const reference = field(page, 'Reference');
  const expectNoPatient = async () => {
    await expect(page.locator('body')).not.toContainText(sent.patient);
  };

  // With the keys only, from the first page to the opened Request.
  await page.goto(STAFF);
  await expectHeading(page, 'Home');
  await tabTo(page, link(page, 'Support'));
  await page.keyboard.press('Enter');
  await expect(link(page, 'Problems')).toHaveCount(0);
  await expectScreen(page, 'Support', mode);
  await tabTo(page, button(page, 'Find'));
  await page.keyboard.press('Enter');
  await expect(reference).toBeFocused();
  await expect(page.getByText('Type a Reference or choose a practice first.')).toBeVisible();
  await expectAccessible(page);
  await page.keyboard.type(sent.reference.toLowerCase().replace('-', ''));
  await page.keyboard.press('Enter');
  await expect(page.getByRole('status')).toHaveText('1 Request');
  await expect(row).toContainText(sent.oldPractice);
  await expectNoPatient();
  await expectAccessible(page);
  await expectUsableWhenNarrow(page);
  await tabTo(page, link(page, sent.reference));
  await page.keyboard.press('Enter');
  await expectScreen(page, `Open Request ${sent.reference}?`, mode);
  await expectNoPatient();
  expect(openings(sent.request)).toBe('0');
  await tabTo(page, button(page, OPEN));
  await page.keyboard.press('Enter');
  await expectScreen(page, `Request ${sent.reference}`, mode);
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
  expect(openings(sent.request)).toBe('1');

  // What is there, and who never is.
  const main = page.locator('main');
  for (const words of [
    ...[sent.patient, '23 April 1961', practice.name, sent.oldPractice],
    ...['Request to an Old Practice', 'Returned', 'The form was signed.'],
  ]) {
    await expect(main).toContainText(words);
  }
  for (const words of [sent.address, staff.name, staff.email, '@']) {
    await expect(main).not.toContainText(words);
  }
  await expect(main.getByRole('textbox')).toHaveCount(0);
  await expectUsableWhenNarrow(page);

  // Going back to it asks again, and nothing of it is left.
  await link(page, TO_SUPPORT).press('Enter');
  await expectHeading(page, 'Support');
  await expect(row).toContainText(sent.reference);
  await page.goBack();
  await expectHeading(page, `Open Request ${sent.reference}?`);
  await expectNoPatient();
  await page.reload();
  await expectHeading(page, `Open Request ${sent.reference}?`);
  await page.goto(`${STAFF}/support/requests/${sent.request}`);
  await expectScreen(page, 'Open this Request?', mode);
  await expectNoPatient();
  expect(openings(sent.request)).toBe('1');
  await button(page, OPEN).press('Enter');
  await expectHeading(page, `Request ${sent.reference}`);
  expect(openings(sent.request)).toBe('2');
  await button(page, 'Open again').press('Enter');
  await expectHeading(page, 'Open this Request?');
  expect(openings(sent.request)).toBe('2');

  // By the practice. Choosing it clears what was typed.
  await link(page, TO_SUPPORT).press('Enter');
  await reference.fill('QQQ-QQQ');
  await page.getByRole('combobox', { name: 'Practice', exact: true }).selectOption(practice.id);
  await expect(reference).toHaveValue('');
  await button(page, 'Find').press('Enter');
  await expect(page.getByRole('status')).toHaveText('1 Request');
  await expect(row).toContainText(sent.reference);

  // From every practice, and the oldest first. Nothing there opens anything by itself.
  await page.getByRole('link', { name: /^Problems \(/ }).press('Enter');
  const stuck = page.getByRole('listitem').filter({ hasText: label });
  await expect(stuck).toHaveCount(2);
  await expect(stuck.first()).toContainText(sent.reference);
  await expect(stuck.first()).toContainText("An email didn't arrive or was marked as spam.");
  await expect(stuck.last()).toContainText(later.reference);
  await expectNoPatient();
  await expectScreen(page, 'Requests with problems', mode);
  await expectUsableWhenNarrow(page);
  await link(page, later.reference).press('Enter');
  await expectHeading(page, `Open Request ${later.reference}?`);
  expect(openings(later.request)).toBe('0');

  await link(page, TO_SUPPORT).press('Enter');
  await link(page, 'Support log').press('Enter');
  await expect(row).toHaveCount(2);
  await expect(row.first()).toContainText(sent.reference);
  await expectNoPatient();
  await expectScreen(page, 'Support log', mode);
  await expectUsableWhenNarrow(page);
  await link(page, TO_SUPPORT).press('Enter');
  await link(page, 'Back to Home').press('Enter');
  await expectHeading(page, 'Home');
}
