import { expect, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import {
  expectHeading,
  expectOnlyRefusals,
  fromDatabase,
  inDatabase,
  inEmailTo,
  openTab,
  secret,
  STAFF,
  tabTo,
} from './steps';
import { enter, newSent } from './uploads';
import { test } from './test';

/** All browsers use the same Directory at the same time, so each has names of its own. */
const INVENTED = {
  running: { light: 'Kestrel', dark: 'Lorikeet' },
  firefox: { light: 'Bilby', dark: 'Pademelon' },
  webkit: { light: 'Dugong', dark: 'Cassowary' },
};

function newOldPractice(name: string, digits: string): string {
  inDatabase(
    'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
      ` VALUES ('${randomUUID()}', '${name}', 'Dubbo', 'NSW', '02555077${digits}',` +
      " 'https://listing.example/request', false)",
  );
  return name;
}

async function choose(page: Page, press: string, name: string) {
  await button(page, press).press('Enter');
  await expectHeading(page, 'Old Practices');
  await field(page, 'Name, suburb or phone number').fill(secret(name));
  await button(page, `${name}, Dubbo, NSW`).press('Enter');
  await expectHeading(page, 'Prepare a Request');
  await expect(page.getByRole('status')).toHaveText(`${name}, Dubbo, NSW is on the form.`);
}

/** WRONG, PREPARE, CHANGE_WAITING, SAME_AGAIN, SIGNED, APPOINTMENT and OTHER_PRACTICE. */
for (const mode of MODES) {
  test(`a Request is prepared, changed and signed in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const invented = INVENTED[browserName][mode];
    const digit = String(Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode));
    const north = newOldPractice(`${invented} North`, `${digit}1`);
    const south = newOldPractice(`${invented} South`, `${digit}2`);
    const patient = secret(`Zoë ${invented}-Invented`);
    const born = secret('23/4/1961');
    const email = secret(`zoe.${invented.toLowerCase()}@patient.example`);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Requests ${label} Clinic`);
    await signInAs(context, newPerson(practice, `Ida ${label}`, 'STAFF'));

    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await link(page, 'Request records').press('Enter');
    await expectScreen(page, 'Prepare a Request', mode);
    await button(page, 'Prepare the Request').press('Enter');
    await expect(field(page, 'Full name')).toBeFocused();
    await expect(page.getByText('Fill in the date of birth.')).toBeVisible();
    await expect(page.getByText('Choose at least one Old Practice.')).toBeVisible();
    await expectAccessible(page);

    // Nothing is lost while the Old Practices are chosen.
    await field(page, 'Full name').fill(patient);
    await field(page, 'Date of birth').fill(born);
    await field(page, 'Email address').fill(email);
    await choose(page, 'Choose an Old Practice', north);
    await choose(page, 'Choose another Old Practice', south);
    await expect(field(page, 'Full name')).toHaveValue(patient);
    await expect(page.getByRole('listitem')).toHaveCount(2);
    await expectScreen(page, 'Prepare a Request', mode);
    await button(page, 'Prepare the Request').press('Enter');
    await expect(page.getByRole('status')).toContainText('The Request is prepared.');
    await expect(page.getByText(/^Reference: .{3}-.{3}$/)).toHaveCount(2);
    await expectScreen(page, 'Request details', mode);
    const address = page.url();
    const pack = /\/prepare\/([0-9a-f-]{36})$/.exec(address)?.[1] ?? '';
    expect(pack).not.toBe('');

    await button(page, `Remove ${south}, Dubbo, NSW`).press('Enter');
    await expect(page.getByText(`${south}, Dubbo, NSW is removed from the form.`)).toBeFocused();
    await field(page, 'Phone number').fill(secret('0491 570 006'));
    await button(page, 'Save the changes').press('Enter');
    await expect(page.getByText('The changes are saved.')).toBeVisible();
    await expect(page.getByRole('listitem')).toHaveCount(1);
    await page.reload();
    await expect(field(page, 'Phone number')).toHaveValue('0491 570 006');
    await expect(page.getByRole('listitem')).toHaveCount(1);

    // The same patient again.
    await page.goto(`${STAFF}/prepare`);
    await field(page, 'Full name').fill(secret(patient.toUpperCase()));
    await field(page, 'Date of birth').fill(born);
    await field(page, 'Email address').fill(email);
    await choose(page, 'Choose an Old Practice', north);
    await button(page, 'Prepare the Request').press('Enter');
    await expect(page.getByRole('alert').filter({ hasText: 'already has an open' })).toBeFocused();
    const first = page.getByRole('link', { name: new RegExp(`${north}, prepared on`) });
    await expect(first).toHaveAttribute('href', /^\/requests\/[0-9a-f-]{36}$/);
    await expectAccessible(page);
    await button(page, 'Prepare it anyway').press('Enter');
    await expect(page.getByRole('status')).toContainText('The Request is prepared.');
    expect(page.url()).not.toBe(address);

    // As the signature will do.
    inDatabase(
      `UPDATE transfers.signing_pack SET signed_at = now() WHERE id = '${pack}';` +
        ' INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)' +
        ' SELECT pack_id, entry_id, practice_id FROM transfers.request' +
        ` WHERE pack_id = '${pack}' AND status = 'WAITING_FOR_SIGNATURE';` +
        " UPDATE transfers.request SET status = 'READY_TO_SEND'" +
        ` WHERE pack_id = '${pack}' AND status = 'WAITING_FOR_SIGNATURE'`,
    );
    await page.goto(address);
    await expect(page.getByText('The form is signed, so these')).toBeVisible();
    await expect(page.getByText('Ready to send')).toBeVisible();
    await expect(page.getByText('Closed by your practice', { exact: true })).toBeVisible();
    await expect(field(page, 'Full name')).toHaveCount(0);
    await field(page, 'Date of the appointment (optional)').fill(secret('3/2/2027'));
    await button(page, 'Save the appointment').press('Enter');
    await expect(page.getByText('The changes are saved.')).toBeVisible();
    await expectScreen(page, 'Request details', mode);
    await button(page, 'Prepare a corrected form').press('Enter');
    await expectScreen(page, 'Prepare a corrected form', mode);
    await expect(field(page, 'Full name')).toHaveValue(patient);

    // Somebody of another practice, with the same address.
    await context.clearCookies();
    const other = newPractice(`Elsewhere ${label} Clinic`);
    await signInAs(context, newPerson(other, `Ned ${label}`, 'STAFF'));
    await page.goto(address);
    await expect(page.getByText("This Request wasn't found in your practice.")).toBeVisible();
    await expect(page.getByRole('main')).not.toContainText(invented);
    await expectAccessible(page);

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

interface Invented {
  practice: string;
  oldPractice: string;
  /** The one who prepared it. */
  email: string;
  patient: string;
  /** Its place among all Requests of all browsers. */
  number: number;
  status?: string;
  /** In SQL. */
  appointment?: string;
  daysAgo?: number;
}

/** One Request with its History, as if somebody had prepared it. Gives its ID. */
function newRequest(one: Invented): string {
  const [pack, request] = [randomUUID(), randomUUID()];
  const { status = 'WAITING_FOR_SIGNATURE', appointment = 'NULL', daysAgo = 0 } = one;
  const at = `now() - interval '${daysAgo} days'`;
  // Digits that a Reference can have.
  const reference = String(one.number).padStart(6, '2').replace(/0/g, 'C').replace(/1/g, 'D');
  const person = `(SELECT id FROM core.person WHERE email = '${one.email}')`;
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,' +
      ' patient_email, someone_else_signs, form_id, prepared_by, prepared_at, appointment_date)' +
      ` VALUES ('${pack}', '${one.practice}', '${secret(one.patient)}', '1961-04-23',` +
      ` '${secret(`patient.${pack}@patient.example`)}', false, '${randomUUID()}', ${person}, ${at},` +
      ` ${appointment});` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at) SELECT '${request}', '${one.practice}', '${pack}', id,` +
      ` '${reference.slice(0, 3)}-${reference.slice(3)}', 'WAITING_FOR_SIGNATURE', ${at}, ${at}` +
      ` FROM transfers.directory_entry WHERE name = '${one.oldPractice}';` +
      ' INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, details, subject_id,' +
      " practice_id) SELECT gen_random_uuid(), 'REQUEST_STATUS_CHANGED', " +
      `${at}, 'PERSON', ${person}, '{"STATUS": {"NEW": "WAITING_FOR_SIGNATURE"}}', '${request}',` +
      ` '${one.practice}'`,
  );
  if (status !== 'WAITING_FOR_SIGNATURE') {
    inDatabase(`UPDATE transfers.request SET status = '${status}' WHERE id = '${request}'`);
  }
  return request;
}

/** As the signature does it, with the Old Practice that the form names. */
function sign(request: string) {
  const one = `FROM transfers.request WHERE id = '${request}'`;
  inDatabase(
    `UPDATE transfers.signing_pack SET signed_at = now() WHERE id = (SELECT pack_id ${one});` +
      ' INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)' +
      ` SELECT pack_id, entry_id, practice_id ${one};` +
      " UPDATE transfers.request SET status = 'READY_TO_SEND', status_since = now()," +
      ` send_by = now() + interval '6 months' WHERE id = '${request}'`,
  );
}

/** At the width of a phone, which a zoom of 200% also gives, every fact can still be read. */
async function expectReadableOnPhone(page: Page, facts: string[]) {
  const size = page.viewportSize();
  // 1280 pixels at 200%, a phone, and the smallest that WCAG asks for (1.4.10).
  for (const width of [640, 375, 320]) {
    await page.setViewportSize({ width, height: 700 });
    for (const fact of facts) {
      const box = await page.getByText(fact, { exact: true }).first().boundingBox();
      expect(box, fact).not.toBeNull();
      expect(box?.x, fact).toBeGreaterThanOrEqual(0);
      expect((box?.x ?? 0) + (box?.width ?? 0), fact).toBeLessThanOrEqual(width);
    }
    const [inner, whole] = await page.evaluate(() => [
      window.innerWidth,
      document.documentElement.scrollWidth,
    ]);
    expect(whole).toBeLessThanOrEqual(inner);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

const patientsOn = (page: Page) => page.getByRole('listitem').getByRole('link').allInnerTexts();

/** ORDER, FINISHED, OPEN_ONE, VIEWED_BY, EMPTY, MANY and OTHER_PRACTICE. */
for (const mode of MODES) {
  test(`the Requests are listed and opened in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const place = Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode);
    // It looks like no name that directory.spec.ts searches for at the same time.
    const oldPractice = newOldPractice(`Skink ${label}`, `${String(place)}3`);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Lists ${label} Clinic`);
    const staff = newPerson(practice, `Una ${label}`, 'STAFF');
    const admin = newPerson(practice, `Ada ${label}`, 'PRACTICE_ADMIN');
    let number = 1000 * (place + 2);
    const add = (name: string, more: Partial<Invented> = {}) =>
      newRequest({
        ...{ practice: practice.id, oldPractice, email: staff.email },
        ...{ patient: `${name} ${label}`, number: number++, ...more },
      });

    // Nothing yet, and from there to the first one.
    await signInAs(context, staff);
    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await link(page, 'All requests').press('Enter');
    await expect(page.getByText('There is no open Request.')).toBeVisible();
    await expectScreen(page, 'All requests', mode);
    await link(page, 'Request records').press('Enter');
    await expectHeading(page, 'Prepare a Request');
    await link(page, 'All requests').press('Enter');
    await expectHeading(page, 'All requests');

    add('Oldest', { daysAgo: 9 });
    add('Past', { daysAgo: 8, appointment: "(now() - interval '3 days')::date" });
    add('Later', { daysAgo: 1, appointment: "(now() + interval '20 days')::date" });
    const soon = add('Soon', { daysAgo: 1, appointment: "(now() + interval '7 days')::date" });
    add('Done', { daysAgo: 5, status: 'COMPLETE' });
    await page.reload();
    await expect(page.getByRole('listitem')).toHaveCount(4);
    expect(await patientsOn(page)).toEqual(
      ['Soon', 'Later', 'Oldest', 'Past'].map((name) => `${name} ${label}`),
    );
    await expectScreen(page, 'All requests', mode);
    await expectReadableOnPhone(page, [
      ...[`Oldest ${label}`, `${oldPractice}, Dubbo, NSW`, 'Waiting for signature', '9 days'],
      ...['Appointment', 'Reference'],
    ]);
    await link(page, 'Finished requests').press('Enter');
    await expect(page.getByRole('listitem')).toHaveCount(1);
    await expect(page.getByRole('listitem')).toContainText('Complete');
    await expectScreen(page, 'Finished requests', mode);
    await link(page, `Done ${label}`).press('Enter');
    await expect(page.getByText('Ended on')).toBeVisible();
    await expectScreen(page, 'Request', mode);

    // One of them. A reload is no other opening, and coming back is one.
    await link(page, 'All requests').press('Enter');
    await link(page, `Soon ${label}`).press('Enter');
    await expect(page.getByText('The status is now: Waiting for signature.')).toBeVisible();
    await expect(page.getByRole('listitem')).toContainText(staff.name);
    await expectScreen(page, 'Request', mode);
    expect(page.url()).toBe(`${STAFF}/requests/${soon}`);
    expect(await page.title()).toBe('Request - FilesAcross');
    await expect(page.getByText(/viewed by/i)).toHaveCount(0);
    await page.reload();
    await expect(page.getByText(`Soon ${label}`)).toBeVisible();
    await expectReadableOnPhone(page, [
      ...[`Soon ${label}`, '23 April 1961', `${oldPractice}, Dubbo, NSW`, '1 day'],
      ...['Appointment', 'Reference', 'The status is now: Waiting for signature.'],
    ]);
    await link(page, 'Open the form of this Request').press('Enter');
    await expectHeading(page, 'Request details');
    // It counts as an opening only once the form is there.
    await expect(field(page, 'Full name')).toHaveValue(`Soon ${label}`);
    await page.goBack();
    await expectHeading(page, 'Request');
    await expect(page.getByText(`Soon ${label}`)).toBeVisible();

    // A Practice Admin sees who it was: the form shows the same, so it counts as well.
    await context.clearCookies();
    await signInAs(context, admin);
    await page.goto(`${STAFF}/requests/${soon}`);
    await expect(page.getByRole('heading', { name: 'Viewed by' })).toBeVisible();
    await expectScreen(page, 'Request', mode);
    await button(page, 'Show who opened this Request').press('Enter');
    const openings = page
      .locator('section section')
      .filter({ has: page.getByRole('heading', { name: 'Viewed by' }) });
    await expect(openings.getByRole('listitem')).toHaveCount(4);
    await expect(openings.getByRole('listitem').first()).toContainText(admin.name);
    await expect(openings.getByRole('listitem').last()).toContainText(staff.name);
    await expectAccessible(page);

    // A practice that has chosen no time zone, seen on a computer in another one.
    inDatabase(
      'INSERT INTO core.history (id, type, happened_at, actor_kind, details, subject_id,' +
        " practice_id) VALUES (gen_random_uuid(), 'INVENTED_LATER', '2026-01-15T13:30:00Z'," +
        ` 'SERVER_COMMAND', '{}', '${soon}', '${practice.id}')`,
    );
    const elsewhere = await browser.newContext({ timezoneId: 'Pacific/Honolulu' });
    await signInAs(elsewhere, admin);
    const there = await elsewhere.newPage();
    await there.goto(`${STAFF}/requests/${soon}`);
    await expect(
      there.getByRole('listitem').filter({ hasText: 'Something changed.' }),
    ).toContainText(/16 January 2026, 12:30\sam/);
    await elsewhere.close();

    // More than one part.
    for (let count = 0; count < 48; count++) {
      add(`Many ${String(count)}`, { daysAgo: 4 });
    }
    await link(page, 'All requests').press('Enter');
    await expect(page.getByRole('listitem')).toHaveCount(50);
    await button(page, 'Show more Requests').press('Enter');
    await expect(page.getByRole('listitem')).toHaveCount(52);
    const patients = await patientsOn(page);
    expect(new Set(patients).size).toBe(52);
    await expect(link(page, patients[50] ?? '')).toBeFocused();
    await expectAccessible(page);

    // Coming back from one of them, by either way, it is as it was.
    for (const isBack of [true, false]) {
      await link(page, patients[50] ?? '').press('Enter');
      await expectHeading(page, 'Request');
      if (isBack) {
        await page.goBack();
      } else {
        await link(page, 'All requests').press('Enter');
      }
      await expect(page.getByRole('listitem')).toHaveCount(52);
      await expect(link(page, patients[50] ?? '')).toBeFocused();
      await expect(link(page, patients[50] ?? '')).toBeInViewport();
    }

    // Somebody of another practice, with the same address.
    await context.clearCookies();
    const other = newPractice(`Beyond ${label} Clinic`);
    await signInAs(context, newPerson(other, `Olga ${label}`, 'PRACTICE_ADMIN'));
    await page.goto(`${STAFF}/requests/${soon}`);
    await expect(page.getByText("This Request wasn't found in your practice.")).toBeVisible();
    await expect(page.getByRole('main')).not.toContainText(label);
    await expectAccessible(page);

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/**
 * PHOTO_ID, MATCHED, MATCHED_NEW, BEFORE_SIGNING, DETAILS_CHANGE, WITHDRAWN_CHECK, CORRECTED and
 * DISBELIEVED.
 */
for (const mode of MODES) {
  test(`a patient is checked, and a signed form is corrected in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const place = Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode);
    const oldPractice = newOldPractice(`Quoll ${label}`, `${String(place)}4`);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Checks ${label} Clinic`);
    const staff = newPerson(practice, `Ivy ${label}`, 'STAFF');
    const patient = `Compared ${label}`;
    const request = newRequest({
      ...{ practice: practice.id, oldPractice, email: staff.email },
      ...{ patient, number: 100_000 + place },
    });
    const REMINDER = /^No check of the patient counts yet/;
    const MISSING = 'The check that this person is the patient is missing.';
    const RECORD = 'Record the check of the patient';
    const choice = (name: string) => page.getByRole('combobox', { name });
    const seenInPerson = async () => {
      await choice('How did you check the patient?').selectOption('Photo ID seen');
      await choice('Where did you see the photo ID?').selectOption('In person');
      await button(page, RECORD).press('Enter');
      await expect(page.getByText('The check of the patient is recorded.')).toBeFocused();
    };

    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests/${request}`);

    await test.step('Staff are reminded before the code, and record the check', async () => {
      await expect(page.getByRole('heading', { name: 'Check of the patient' })).toBeVisible();
      await expect(page.getByText(REMINDER)).toBeVisible();
      await expect(page.getByText(/^Don't write the number of a document/)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await button(page, RECORD).press('Enter');
      await expect(choice('How did you check the patient?')).toBeFocused();
      await expect(page.getByText('Choose how you checked the patient.')).toBeVisible();
      await expectAccessible(page);
      await choice('How did you check the patient?').selectOption(
        'Details matched with our own file',
      );
      await choice('Was this patient known to you before this request?').selectOption('No');
      await expect(page.getByText(/^Then your own file isn't enough/)).toBeVisible();
      await expect(button(page, RECORD)).toHaveCount(0);
      await expectReadableOnPhone(page, [patient]);
      await choice('Was this patient known to you before this request?').selectOption('Yes');
      await button(page, RECORD).press('Enter');
      await expect(page.getByText('The check of the patient is recorded.')).toBeFocused();
      await expect(page.getByText(REMINDER)).toHaveCount(0);
      await expect(
        page.getByText(/^The check of the patient was recorded\. Details/),
      ).toBeVisible();
      await expectReadableOnPhone(page, [patient]);
    });

    await test.step('another name ends the check', async () => {
      await link(page, 'Open the form of this Request').press('Enter');
      await expect(page.getByText(/^This patient was checked\./)).toBeVisible();
      await expectAccessible(page);
      await field(page, 'Full name').fill(secret(`Other ${label}`));
      await button(page, 'Save the changes').press('Enter');
      await expect(
        page.getByText(/^The changes are saved\. The check of the patient/),
      ).toBeVisible();
      await expectAccessible(page);
      await page.goto(`${STAFF}/requests/${request}`);
      await expect(page.getByText(/^The last check doesn't count any more/)).toBeVisible();
      await expect(page.getByText(REMINDER)).toBeVisible();
      await expectAccessible(page);
    });

    await test.step('after the signature, the page says what is missing', async () => {
      sign(request);
      await page.reload();
      await expect(page.getByText("This Request can't be sent now:")).toBeVisible();
      await expect(page.getByText(MISSING, { exact: true })).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await seenInPerson();
      await expect(page.getByText(MISSING, { exact: true })).toHaveCount(0);
      await button(page, 'Withdraw the check of the patient').press('Enter');
      await expect(page.getByText(/^The check of the patient is withdrawn, so/)).toBeFocused();
      await expect(page.getByText(MISSING, { exact: true })).toBeVisible();
      await expectAccessible(page);
      await seenInPerson();
    });

    await test.step('a corrected form needs a new signature and a new check', async () => {
      await link(page, 'Prepare a corrected form').press('Enter');
      await expectScreen(page, 'Prepare a corrected form', mode);
      await expect(field(page, 'Full name')).toHaveValue(`Other ${label}`);
      await field(page, 'Phone number').fill(secret('0491 570 006'));
      await button(page, 'Prepare the Request').press('Enter');
      await expect(page.getByText('You are correcting this one.')).toBeVisible();
      await expectAccessible(page);
      await button(page, 'Prepare it anyway').press('Enter');
      await expect(page.getByRole('status')).toContainText('The Request is prepared.');
      await expect(page.getByRole('heading', { name: 'Close the old Requests' })).toBeVisible();
      await expectScreen(page, 'Request details', mode);
    });

    await test.step('the old one is only closed when Staff say so', async () => {
      const close = page.getByRole('button', { name: new RegExp(`^Close .{3}-.{3}, Quoll`) });
      await close.press('Enter');
      await expect(
        page.getByText(
          /You can open it again before \d+ \w+ \d{4}, without a new signature\. It stays/,
        ),
      ).toBeFocused();
      await expectReadableOnPhone(page, []);
      await button(page, 'Keep it open').press('Enter');
      await expect(close).toBeFocused();
      await close.press('Enter');
      await button(page, 'Close this old Request').press('Enter');
      await expect(page.getByText(/^.{3}-.{3} is closed\.$/)).toBeFocused();
      await expectAccessible(page);
    });

    await test.step('somebody who is not believed gets nothing sent', async () => {
      await link(page, 'All requests').press('Enter');
      await expect(page.getByRole('listitem')).toHaveCount(1);
      await link(page, `Other ${label}`).press('Enter');
      await expect(page.getByText(REMINDER)).toBeVisible();
      await button(page, 'Close it for another reason').press('Enter');
      const words = "We don't believe that this person is the patient";
      await choice('Reason').selectOption(words);
      await expectAccessible(page);
      await button(page, 'Close this Request').press('Enter');
      await expect(page.getByText(`Closed by your practice: ${words}`).first()).toBeVisible();
      await expectScreen(page, 'Request', mode);
      // It can be a mistake, so it can be opened again, with a warning.
      await expect(page.getByText(/^Somebody closed it because they didn't believe/)).toBeVisible();
      await button(page, 'Open it again').press('Enter');
      await expect(page.getByText('This Request is open again. Nothing was sent.')).toBeFocused();
      await expectScreen(page, 'Request', mode);
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** SEND, UNDO, UNDO_THEN_SEND and RETURNED, and one that can't be sent yet. */
for (const mode of MODES) {
  test(`a Request is sent to the Old Practice in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const place = Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode);
    // As above, they look like no name of directory.spec.ts.
    const oldPractice = newOldPractice(`Tawny ${label}`, `${String(place)}5`);
    const unknown = newOldPractice(`Gecko ${label}`, `${String(place)}6`);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Sending ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Abe ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Sue ${label}`, 'STAFF');
    const patient = `Wanted ${label}`;
    const [request, other] = [oldPractice, unknown].map((name, index) => {
      const one = newRequest({
        ...{ practice: practice.id, oldPractice: name, email: staff.email },
        ...{ patient, number: 200_000 + place * 10 + index },
      });
      sign(one);
      inDatabase(
        'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
          " SELECT r.pack_id, r.practice_id, 'RECORDED', 'PHOTO_ID_IN_PERSON', p.id, now()" +
          ` FROM transfers.request r, core.person p WHERE r.id = '${one}' AND p.email = '${staff.email}'`,
      );
      return one;
    });
    const address = secret(`records.${label.replace(' ', '.')}@old.example`);
    inDatabase(
      'INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing, address,' +
        ' called_by, called_at, ended_at, needs_second, state)' +
        ` SELECT gen_random_uuid(), '${practice.id}', e.id, gen_random_uuid(), e.phone,` +
        ` 'https://listing.example/called', '${address}', p.id, now(), now(), false, 'CONFIRMED'` +
        ' FROM core.person p, transfers.directory_entry e' +
        ` WHERE p.email = '${staff.email}' AND e.name = '${oldPractice}';` +
        ' INSERT INTO transfers.directory_address (entry_id, address)' +
        ` SELECT id, '${address}' FROM transfers.directory_entry WHERE name = '${oldPractice}'`,
    );
    const title = page.getByRole('heading', { level: 2, name: 'Sending', exact: true });
    const urgent = page.getByRole('checkbox', { name: 'Mark it as urgent' });

    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests/${request ?? ''}`);

    await test.step('Staff see where it goes, mark it as urgent and undo it', async () => {
      await expect(page.getByRole('heading', { name: 'Send this Request' })).toBeVisible();
      await expect(page.getByText(address, { exact: true })).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectReadableOnPhone(page, [address, 'Mark it as urgent']);
      await urgent.press('Space');
      await button(page, 'Send the Request').press('Enter');
      await expect(page.getByText(/^The Request leaves in a few seconds/)).toBeVisible();
      await expect(title).toBeFocused();
      await button(page, 'Undo').press('Enter');
      await expect(page.getByText(/^It wasn't sent\./)).toBeVisible();
      await expect(page.getByRole('heading', { name: 'Send this Request' })).toBeFocused();
      await expect(urgent).toBeChecked();
      await expectAccessible(page);
    });

    await test.step('it is sent once, and the page says so by itself', async () => {
      await button(page, 'Send the Request').press('Enter');
      await expect(button(page, 'Undo')).toBeVisible();
      await expectAccessible(page);
      await expect(page.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
      await expect(title).toBeFocused();
      await expect(
        page.getByText('The status changed from "Ready to send" to "Sent".'),
      ).toBeVisible();
      await expect(page.getByText('0 of 4', { exact: true })).toBeVisible();
      await expect(page.getByText(/^The next reminder is due on the morning of /)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectReadableOnPhone(page, [address, 'Reminders sent']);
    });

    await test.step('the email says nothing about the patient', async () => {
      const email = await inEmailTo(address, /^([^]+)$/);
      secret(/\/upload#(\S+)/.exec(email)?.[1] ?? '');
      expect(email).toContain(`\nSubject: Urgent: Records request from ${practice.name} (ref `);
      expect(email).toContain(`\nSender: ${practice.name}, by FilesAcross\n`);
      expect(email).toContain(`\nReply-To: inbox.${practice.id}@clinic.example\n`);
      expect(email).toMatch(/\nhttps:\/\/secure\.localhost:\d+\/upload#[\w-]{43}\n/);
      expect(email).toContain('\n**If you charge a fee, the patient pays it, not us.**\n');
      // The characters of these two are random, so they can hold any year.
      const written = email.replace(practice.id, '').replace(/#\S+/, '');
      for (const about of [patient, '1961', '@patient.example', staff.name]) {
        expect(written).not.toContain(about);
      }
      const visitor = await open(browser, mode);
      await visitor.page.goto(/^https:\S+\/upload#\S+$/m.exec(email)?.[0] ?? '');
      await expectHeading(visitor.page, `${practice.name} is asking for a patient's records`);
      expect(visitor.mistakes).toEqual([]);
      await visitor.context.close();
    });

    await test.step('Staff see that it came back, and must phone', async () => {
      // The Patient got an email about the same Request.
      inDatabase(
        "UPDATE core.email SET report = 'RETURNED' WHERE template = 'REQUEST'" +
          ` AND about_id = '${request ?? ''}'`,
      );
      await page.reload();
      await expect(page.getByText(/^The email came back\. No practice can send/)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await link(page, 'All requests').press('Enter');
      await expect(page.getByText('The email came back')).toBeVisible();
      await expectScreen(page, 'All requests', mode);
    });

    await test.step('without a confirmed address, the page leads to the Old Practice', async () => {
      await page.goto(`${STAFF}/requests/${other ?? ''}`);
      await expect(page.getByText(/^Nobody has confirmed an email address/)).toBeVisible();
      await expect(button(page, 'Send the Request')).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await link(page, 'Open this Old Practice').press('Enter');
      await expect(page.getByRole('main')).toContainText(unknown);
      await expect(page.getByText(/^There is no confirmed email address/)).toBeVisible();
      await expectAccessible(page);
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/**
 * As if the Old Practice had sent these and the practice had received them. They are in no store, so
 * nobody can download them: upload.spec.ts does that with real ones. Gives the IDs.
 */
function receive(practice: string, request: string, names: readonly string[], round = 1): string[] {
  const delivery = randomUUID();
  const files = names.map((name) => ({ id: randomUUID(), name: secret(name) }));
  inDatabase(
    "SET session_replication_role = replica; UPDATE transfers.request SET status = 'RECEIVED'," +
      ` status_since = now() WHERE id = '${request}';` +
      ' INSERT INTO transfers.delivery (id, practice_id, request_id, round, state, made_at, kind,' +
      " sender_name, press, sent_at, released_at, left_out) VALUES ('" +
      `${delivery}', '${practice}', '${request}', ${String(round)}, 'SENT', now(), 'FULL',` +
      ` '${secret(`Petra ${delivery}`)}', '${randomUUID()}', now(), now(), '{}');` +
      files
        .map(
          ({ id, name }, place) =>
            ' INSERT INTO core.incoming_file (id, practice_id, purpose, subject_id, stored_name, name,' +
            ' size, modified, part_size, state, started_at, finished_at, etag, delete_at, compared,' +
            ` passed_at, next_try, number) VALUES ('${id}', '${practice}', 'RECORD', '${delivery}',` +
            ` '${randomUUID()}', '${name}', 1000, 1, 1, 'PASSED', now(), now(), 'tag',` +
            " now() + interval '30 days', 'MATCHED', now(), now() + interval '60 days'," +
            ` ${String(place + 1)});`,
        )
        .join(''),
  );
  return files.map(({ id }) => id);
}

const isIn = (files: readonly string[]) => `id IN ('${files.join("', '")}')`;
const findVirus = (...files: string[]) => {
  inDatabase(`UPDATE core.incoming_file SET virus_found_at = now() WHERE ${isIn(files)}`);
};

/** Nothing is cut off on the smallest screen of WCAG (1.4.10), nor with letters twice as big (1.4.4). */
async function expectRoom(page: Page) {
  const size = page.viewportSize();
  for (const [width, letters] of [
    [320, ''],
    [1280, '200%'],
  ] as const) {
    await page.setViewportSize({ width, height: 800 });
    await page.evaluate((fontSize) => {
      document.documentElement.style.fontSize = fontSize;
    }, letters);
    const [inner, whole] = await page.evaluate(() => [
      window.innerWidth,
      document.documentElement.scrollWidth,
    ]);
    expect(whole).toBeLessThanOrEqual(inner);
    await expectAccessible(page);
  }
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '';
  });
  if (size) {
    await page.setViewportSize(size);
  }
}

/** NOT_ALL, RIGHT, TWICE, and a virus that is found while somebody reads. */
for (const mode of MODES) {
  test(`received files are confirmed and deleted in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `Right ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Gwen ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Omar ${label}`, 'STAFF');
    const { context, page, mistakes } = await open(browser, mode);
    const title = (name: string) => page.getByRole('heading', { name, exact: true });
    const names = ['a', 'b', 'c'].map((letter) => `invented-${letter}-${label}.pdf`);

    await test.step('not before every file was downloaded', async () => {
      const sent = await newSent(browser, practice.id, staff, label);
      // Names of people stand between marks that keep their direction.
      const who = `\u2068${sent.patient}\u2069`;
      const files = receive(practice.id, sent.request, names);
      await signInAs(context, staff);
      await page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(title(`Do all these files belong to ${who}?`)).toBeVisible();
      await expect(page.getByText('Download every file first. Still to download:')).toBeVisible();
      await expect(button(page, `Yes, all are ${who}'s`)).toHaveCount(0);
      await expectScreen(page, 'Request', mode);

      inDatabase(`UPDATE core.incoming_file SET first_downloaded_at = now() WHERE ${isIn(files)}`);
      await page.reload();
      await tabTo(page, button(page, `Yes, all are ${who}'s`));
      await page.keyboard.press('Enter');
      await expect(title(`Confirm all 3 files are ${who}'s?`)).toBeFocused();
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);

      // Found while somebody reads the question.
      findVirus(files[2] ?? '');
      await tabTo(page, button(page, 'Confirm and delete'));
      await page.keyboard.press('Enter');
      await expect(
        page.getByText(
          "The files here aren't the same any more. Please check them again. Nothing was confirmed or deleted.",
        ),
      ).toBeFocused();
      await expect(
        page.getByText('Somebody had downloaded it before that, so there can be a copy.'),
      ).toBeVisible();
      await expect(title(`Do all the files that you can download belong to ${who}?`)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      const yes = button(page, `Yes, all that can be downloaded are ${who}'s`);
      await tabTo(page, yes);
      await page.keyboard.press('Enter');
      await expect(title(`Confirm the 2 files that can be downloaded are ${who}'s?`)).toBeFocused();
      await expect(
        page.getByText("We'll also delete 1 blocked file, which nobody can download."),
      ).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await page.keyboard.press('Escape');
      await expect(yes).toBeFocused();

      findVirus(files[1] ?? '');
      await page.reload();
      await expect(title(`Does the file that you can download belong to ${who}?`)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await tabTo(page, button(page, `Yes, it is ${who}'s`));
      await page.keyboard.press('Enter');
      await expect(title(`Confirm the file that can be downloaded is ${who}'s?`)).toBeFocused();
      await expectScreen(page, 'Request', mode);
      await tabTo(page, button(page, 'Confirm and delete'));
      await page.keyboard.press('Enter');
      await expect(
        page.getByText(
          'Confirmed. Nobody can start a new download, and FilesAcross is deleting its copies.',
        ),
      ).toBeVisible();
      await expectHeading(page, 'Request');
      await expect(page.getByText('Complete', { exact: true }).first()).toBeVisible();
      for (const name of names) {
        await expect(page.getByText(name)).toHaveCount(0);
      }
      await expect(
        page.getByText('2 more files were blocked because of a virus.', { exact: false }),
      ).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);
      expect(
        fromDatabase(
          `SELECT count(*) FROM core.incoming_file WHERE ${isIn(files)} AND state = 'PASSED'`,
        ),
      ).toBe('0');
      await inEmailTo(sent.address, /(Files confirmed now: 1\.)/);
      await inEmailTo(`inbox.${practice.id}@clinic.example`, /(Files confirmed now: 1\.)/);
    });

    await test.step('once, although two people press', async () => {
      const second = await newSent(browser, practice.id, staff, `${label} again`);
      const who = `\u2068${second.patient}\u2069`;
      const files = receive(practice.id, second.request, [`invented-d-${label}.pdf`]);
      inDatabase(`UPDATE core.incoming_file SET first_downloaded_at = now() WHERE ${isIn(files)}`);
      await page.goto(`${STAFF}/requests/${second.request}`);
      const other = await openTab(context, `${STAFF}/requests/${second.request}`);
      for (const one of [page, other]) {
        await expect(
          one.getByRole('heading', { name: `Does this file belong to ${who}?`, exact: true }),
        ).toBeVisible();
        await button(one, `Yes, it is ${who}'s`).press('Enter');
        await expect(
          one.getByRole('heading', { name: `Confirm this file is ${who}'s?`, exact: true }),
        ).toBeFocused();
      }
      await expectScreen(page, 'Request', mode);
      await button(page, 'Go back').press('Enter');
      await expectScreen(page, 'Request', mode);
      await button(page, `Yes, it is ${who}'s`).press('Enter');
      for (const one of [page, other]) {
        await button(one, 'Confirm and delete').press('Enter');
        await expect(one.getByText(/^Confirmed\. Nobody can start a new download/)).toBeVisible();
      }
      expect(
        fromDatabase(
          `SELECT count(*) FROM transfers.receipt WHERE request_id = '${second.request}' AND kind = 'DELIVERY'`,
        ),
      ).toBe('1');
      await other.close();
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** ASK, EMPTY, CHECK_MISSING, TWICE, OLD_FILES and NEW_FILES, on both sides. */
for (const mode of MODES) {
  test(`more files are asked for and come in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `Missing ${project.name} ${mode}`;
    const practice = newPractice(`${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Nils ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Ute ${label}`, 'STAFF');
    const { context, page, mistakes } = await open(browser, mode);
    const visitor = await open(browser, mode);
    const sent = await newSent(browser, practice.id, staff, label);
    const files = receive(practice.id, sent.request, [`invented-first-${label}.pdf`]);
    const old = `\u2068${sent.oldPractice}\u2069`;
    const message = secret(`Page 2 for ${sent.patient}\n<b>and the blood test</b>`);
    const title = page.getByRole('heading', { name: `Ask ${old} for more files`, exact: true });
    const needs = `${practice.name} needs more files`;

    await test.step('not before the patient was checked', async () => {
      await signInAs(context, staff);
      await page.goto(`${STAFF}/requests/${sent.request}`);
      await tabTo(page, button(page, 'Ask for more files'));
      await page.keyboard.press('Enter');
      await expect(title).toBeFocused();
      await expect(field(page, 'What is missing?')).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await button(page, 'Go back').press('Enter');
      await expect(button(page, 'Ask for more files')).toBeFocused();
      inDatabase(
        'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
          ` SELECT '${sent.pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', id, now()` +
          ` FROM core.person WHERE email = '${staff.email}'`,
      );
      await page.reload();
    });

    await test.step('Staff write what is missing, and it is sent once', async () => {
      const other = await openTab(context, `${STAFF}/requests/${sent.request}`);
      await button(other, 'Ask for more files').press('Enter');
      await field(other, 'What is missing?').fill('Something else');

      await button(page, 'Ask for more files').press('Enter');
      await expect(title).toBeFocused();
      await expect(
        page.getByText(`We email a new link to ${sent.address} now. The old link stops working.`),
      ).toBeVisible();
      await tabTo(page, button(page, 'Send'));
      await page.keyboard.press('Enter');
      await expect(page.getByText('Write what is missing.')).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);
      await field(page, 'What is missing?').fill(message);
      await tabTo(page, button(page, 'Send'));
      await page.keyboard.press('Enter');
      await expect(
        page.getByText(`${old} was asked for more files.`, { exact: false }),
      ).toBeVisible();
      await expectHeading(page, 'Request');
      await expect(page.getByText('Sent', { exact: true }).first()).toBeVisible();
      await expect(page.getByText('<b>and the blood test</b>', { exact: false })).toBeVisible();
      await expect(title).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);

      // Whoever was later sees that, and loses nothing.
      await button(other, 'Send').press('Enter');
      await expect(other.getByText('<b>and the blood test</b>', { exact: false })).toBeVisible();
      await expect(field(other, 'What is missing?')).toHaveValue('Something else');
      await expect(button(other, 'Send')).toHaveCount(0);
      await expectScreen(other, 'Request', mode);
      await other.close();
      expect(
        fromDatabase(
          `SELECT count(*) FROM transfers.files_asked WHERE request_id = '${sent.request}'`,
        ),
      ).toBe('1');
    });

    await test.step('the old practice reads it only behind the new link', async () => {
      await visitor.page.goto(sent.link);
      await expect(visitor.page.getByText(needs)).toHaveCount(0);
      await expect(button(visitor.page, 'Send me a code')).toHaveCount(0);
      const link = await inEmailTo(sent.address, /^(http\S+\/upload#\S+)$/m);
      secret(link.split('#')[1] ?? '');
      await inEmailTo(sent.address, /(We need more files for our signed request)/);
      await enter(visitor.page, { ...sent, link });
      await expect(
        visitor.page.getByRole('heading', { level: 2, name: needs, exact: true }),
      ).toBeVisible();
      await expect(
        visitor.page.getByText('<b>and the blood test</b>', { exact: false }),
      ).toBeVisible();
      await expect(visitor.page.getByText(`invented-first-${label}.pdf`)).toHaveCount(0);
      // It is asked for these, and not for the whole record again.
      await expect(
        visitor.page.getByRole('radio', { name: 'Everything that is asked for here' }),
      ).toBeVisible();
      await expect(visitor.page.getByRole('radio', { name: 'Full record' })).toHaveCount(0);
      await expectScreen(visitor.page, `The records of ${sent.patient}`, mode);
      await expectRoom(visitor.page);
      const kept = await visitor.page.evaluate(() =>
        JSON.stringify({
          ...{ address: window.location.href, title: document.title },
          ...{ state: window.history.state as unknown, localStorage, sessionStorage },
        }),
      );
      expect(kept).not.toMatch(/blood|Page 2/);
    });

    let more: string[] = [];
    await test.step('the new files stand beside the first ones', async () => {
      more = receive(practice.id, sent.request, [`invented-second-${label}.pdf`], 2);
      await page.reload();
      for (const name of ['first', 'second']) {
        await expect(page.getByText(`invented-${name}-${label}.pdf`).first()).toBeVisible();
      }
      await expect(page.getByRole('heading', { level: 3, name: /^Files of / })).toHaveCount(2);
      await expect(
        page.getByText('Everything that was asked for, as', { exact: false }),
      ).toHaveCount(1);
      await page.getByText('1 earlier message', { exact: true }).click();
      await expect(page.getByText('<b>and the blood test</b>', { exact: false })).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);
      expect(
        fromDatabase(
          `SELECT count(*) FROM core.incoming_file WHERE ${isIn(files)} AND state = 'PASSED'`,
        ),
      ).toBe('1');
    });

    await test.step('nobody records another way while files wait for somebody', async () => {
      inDatabase(
        "SET session_replication_role = replica; UPDATE transfers.request SET status = 'OPENED', status_since = now()" +
          ` WHERE id = '${sent.request}'`,
      );
      await page.reload();
      await expect(page.getByText(/^You can't record this yet\./)).toBeVisible();
      await expect(
        page.getByRole('heading', { name: 'Arrived another way', exact: true }),
      ).toBeVisible();
      await expect(button(page, 'Arrived another way')).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);
    });

    await test.step('only files with a virus are left, which is no record', async () => {
      findVirus(...files, ...more);
      inDatabase(
        "SET session_replication_role = replica; UPDATE transfers.request SET status = 'COMPLETE', status_since = now()," +
          ` arrived_at = now(), arrived_by = 'USB' WHERE id = '${sent.request}'`,
      );
      await page.reload();
      await expect(
        page.getByRole('heading', { name: '2 files with a virus are still here', exact: true }),
      ).toBeVisible();
      await expect(
        page.getByText("Nobody can open them, and you don't need to do anything."),
      ).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await expectRoom(page);
      // As if the time of the second one was over.
      inDatabase(
        'SET session_replication_role = replica; WITH gone AS (DELETE FROM core.incoming_file' +
          ` WHERE ${isIn(more)} RETURNING subject_id)` +
          ' DELETE FROM transfers.delivery WHERE id IN (SELECT subject_id FROM gone)',
      );
      await page.reload();
      await expect(
        page.getByRole('heading', { name: 'One file with a virus is still here', exact: true }),
      ).toBeVisible();
      await expect(
        page.getByText("Nobody can open it, and you don't need to do anything."),
      ).toBeVisible();
      await expectScreen(page, 'Request', mode);
    });

    expectOnlyRefusals(mistakes);
    expectOnlyRefusals(visitor.mistakes);
    await visitor.context.close();
    await context.close();
  });
}
