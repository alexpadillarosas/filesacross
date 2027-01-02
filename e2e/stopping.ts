import { expect, type Browser, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, open, type Mode } from './screens';
import { expectHeading, inDatabase, STAFF } from './steps';
import { enter, newSent, OPENED } from './uploads';

const SUSPENDED = "Your practice's account is suspended";
const NO_NEW = /^FilesAcross has stopped new requests for your practice\./;

/** At the width of a phone, nothing is wider than the page. */
async function expectUsableOnPhone(page: Page) {
  const size = page.viewportSize();
  await page.setViewportSize({ width: 320, height: 568 });
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth),
  ).toBeLessThanOrEqual(0);
  await expectAccessible(page);
  if (size) {
    await page.setViewportSize(size);
  }
}

/**
 * The Super Admin stops new Requests of a practice, suspends it, and lets it go on, while its Staff and
 * an Old Practice have a page open. Another practice notices nothing. Chrome does it in
 * sign-in.spec.ts and the others in super-admin.spec.ts, because there is only one Super Admin.
 */
export async function stopPractices(browser: Browser, page: Page, mode: Mode, label: string) {
  const practice = newPractice(`Stopped ${label} Clinic`);
  const other = newPractice(`Untouched ${label} Rooms`);
  const admin = newPerson(practice, `Rhea ${label}`, 'PRACTICE_ADMIN');
  const staff = newPerson(practice, `Otto ${label}`, 'STAFF');
  const otherStaff = newPerson(other, `Nia ${label}`, 'STAFF');
  checkCompletely(practice, admin);
  const sent = await newSent(browser, practice.id, staff, `Held ${label}`);
  // Files were asked for since, so it still counts.
  inDatabase(
    `UPDATE transfers.request SET arrived_by = 'USB', arrived_at = now() WHERE id = '${sent.request}'`,
  );

  const clinic = await open(browser, mode);
  await signInAs(clinic.context, staff);
  const others = await open(browser, mode);
  await signInAs(others.context, otherStaff);
  await others.page.goto(`${STAFF}/requests`);
  await expectHeading(others.page, 'All requests');
  const visitor = await open(browser, mode);
  await enter(visitor.page, sent);
  await expect(visitor.page.getByText(sent.patient).first()).toBeVisible();

  // Stop new Requests. Whoever has the page open reads it there.
  await clinic.page.goto(`${STAFF}/prepare`);
  await expect(clinic.page.getByText(NO_NEW)).toHaveCount(0);
  await field(clinic.page, 'Full name').fill('Half Typed');
  await page.goto(`${STAFF}/practices`);
  await link(page, `Suspend or stop ${practice.name}`).press('Enter');
  await expect(page.getByText("It isn't suspended.")).toBeVisible();
  // How many records arrived another way, and nothing that leads to one (Story 5.7).
  const numbers = page.getByRole('table', { name: 'Arrived another way' });
  await expect(numbers.getByRole('row')).toHaveText([
    'USB stick1',
    'Paper0',
    'Secure messaging0',
    'Another way0',
    'Total1',
  ]);
  await expect(numbers.getByRole('link')).toHaveCount(0);
  await expect(page.getByRole('main')).not.toContainText(sent.reference);
  await expectUsableOnPhone(page);
  await expectScreen(page, 'Suspend or stop a practice', mode);
  await button(page, 'Stop new requests…').press('Enter');
  await expectScreen(page, 'Stop new requests of this practice?', mode);
  await button(page, `Stop new requests of ${practice.name}`).press('Enter');
  await expect(field(page, 'Reason')).toBeFocused();
  await expect(page.getByText('Write down why.')).toBeVisible();
  await expectAccessible(page);
  await field(page, 'Reason').fill('Invented reason one');
  await button(page, `Stop new requests of ${practice.name}`).press('Enter');
  await expect(page.getByRole('status')).toHaveText(
    `New requests of ${practice.name} are stopped now.`,
  );
  await expect(clinic.page.getByText(NO_NEW)).toBeVisible();
  // What was typed stays, and nothing can be prepared with it.
  await expect(field(clinic.page, 'Full name')).toHaveValue('Half Typed');
  await expect(button(clinic.page, 'Prepare the Request')).toHaveAttribute('aria-disabled', 'true');
  await expect(clinic.page.getByText(/^This can't be prepared now,/)).toBeVisible();
  await expectAccessible(clinic.page);
  await expectUsableOnPhone(clinic.page);
  await clinic.page.reload();
  await expectHeading(clinic.page, 'Prepare a Request');
  await expect(clinic.page.getByText(NO_NEW)).toBeVisible();
  await expect(clinic.page.getByRole('textbox')).toHaveCount(0);
  await expectAccessible(clinic.page);
  await clinic.page.goto(STAFF);
  await expect(clinic.page.getByText(NO_NEW)).toBeVisible();
  await expect(link(clinic.page, 'Request records')).toHaveCount(0);
  await expectScreen(clinic.page, 'Home', mode);

  // Suspend it as well.
  await clinic.page.goto(`${STAFF}/requests/${sent.request}`);
  await expect(clinic.page.getByText(sent.patient).first()).toBeVisible();
  await button(page, 'Suspend it…').press('Enter');
  await expect(page.getByText('It has 1 open Request. 2 people belong to it.')).toBeVisible();
  await field(page, 'Reason').fill('Invented reason two');
  await expectScreen(page, 'Suspend this practice?', mode);
  await expectUsableOnPhone(page);
  await button(page, `Suspend ${practice.name}`).press('Enter');
  await expect(page.getByRole('status')).toContainText(`${practice.name} is suspended now.`);
  await expect(page.getByText('Reason: Invented reason two')).toBeVisible();
  await expectAccessible(page);

  // Staff are signed out, and nothing of the patient stays. Signed in again, they see one page.
  await expectHeading(clinic.page, 'Sign in');
  await expect(clinic.page.getByText(sent.patient)).toHaveCount(0);
  await signInAs(clinic.context, staff);
  for (const path of ['', '/requests', `/requests/${sent.request}`, '/prepare', '/people']) {
    await clinic.page.goto(STAFF + path);
    await expectHeading(clinic.page, SUSPENDED);
  }
  await expect(clinic.page.getByText('Contact FilesAcross.')).toBeVisible();
  await expect(clinic.page.locator('main')).not.toContainText(/reason|20\d\d/i);
  await expectScreen(clinic.page, SUSPENDED, mode);
  await expectUsableOnPhone(clinic.page);
  await link(clinic.page, 'Account security').press('Enter');
  await expectScreen(clinic.page, 'Account security', mode);
  await link(clinic.page, 'Back to Home').press('Enter');
  await expectHeading(clinic.page, SUSPENDED);

  // The open page of the Old Practice loses the patient with its next question to the server.
  await expect(async () => {
    await visitor.page.evaluate(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await expectHeading(visitor.page, 'This request is on hold');
  }).toPass({ timeout: 60_000 });
  await expectScreen(visitor.page, 'This request is on hold', mode);
  for (const fact of [sent.patient, practice.name, sent.reference, '(02) 5550 1999']) {
    await expect(visitor.page.locator('body')).not.toContainText(fact);
  }

  // Nobody else notices anything.
  await others.page.reload();
  await expectHeading(others.page, 'All requests');
  await page.goto(`${STAFF}/practices`);
  const row = page.getByRole('listitem').filter({ hasText: practice.name });
  await expect(row).toContainText('Suspended since');
  await expect(row).toContainText('New requests stopped since');
  await expect(page.getByRole('listitem').filter({ hasText: other.name })).not.toContainText(
    'since',
  );
  await expectAccessible(page);

  // Ending asks about the sign-ins first.
  await link(page, `Suspend or stop ${practice.name}`).press('Enter');
  await button(page, 'End the suspension…').press('Enter');
  await expect(page.getByText(`${admin.name}: Practice Admin`)).toBeVisible();
  await expectScreen(page, 'End this suspension?', mode);
  await button(page, `End the suspension of ${practice.name}`).press('Enter');
  await expect(page.getByText(/^Tick this only when it is true\./)).toBeVisible();
  await expectAccessible(page);
  await page.getByRole('checkbox').press('Space');
  await button(page, `End the suspension of ${practice.name}`).press('Enter');
  await expect(page.getByRole('status')).toContainText('has ended.');
  await expectHeading(clinic.page, 'Sign in');
  await button(page, 'Allow new requests again…').press('Enter');
  await expectScreen(page, 'Allow new requests of this practice again?', mode);
  await button(page, `Allow new requests of ${practice.name} again`).press('Enter');
  await expect(page.getByRole('status')).toContainText('can prepare and send new requests again');
  await expect(page.getByText("They aren't stopped.")).toBeVisible();

  // Everything is there again, with a new sign-in and a new code.
  await signInAs(clinic.context, staff);
  await clinic.page.goto(`${STAFF}/requests/${sent.request}`);
  await expect(clinic.page.getByText(sent.patient).first()).toBeVisible();
  await visitor.page.goto(sent.link);
  await expect(button(visitor.page, 'Send me a code')).toBeVisible();
  await expect(visitor.page.getByRole('heading', { level: 1 })).not.toHaveText(OPENED);

  for (const { context, mistakes } of [clinic, others, visitor]) {
    expect(mistakes).toEqual([]);
    await context.close();
  }
}
