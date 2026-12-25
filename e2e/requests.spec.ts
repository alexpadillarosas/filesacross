import { expect, test, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { expectAccessible } from './apps';
import { newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';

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
    await link(page, 'Prepare a Request').press('Enter');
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
    await expect(first).toHaveAttribute('href', `/prepare/${pack}`);
    await expectAccessible(page);
    await button(page, 'Prepare it anyway').press('Enter');
    await expect(page.getByRole('status')).toContainText('The Request is prepared.');
    expect(page.url()).not.toBe(address);

    // As the signature will do.
    inDatabase(
      "UPDATE transfers.request SET status = 'READY_TO_SEND'" +
        ` WHERE pack_id = '${pack}' AND status = 'WAITING_FOR_SIGNATURE'`,
    );
    inDatabase(`UPDATE transfers.signing_pack SET signed_at = now() WHERE id = '${pack}'`);
    await page.goto(address);
    await expect(page.getByText('The patient has signed')).toBeVisible();
    await expect(page.getByText('Ready to send')).toBeVisible();
    await expect(page.getByText('Closed by your practice', { exact: true })).toBeVisible();
    await expect(field(page, 'Full name')).toHaveCount(0);
    await field(page, 'Date of the appointment (optional)').fill(secret('3/2/2027'));
    await button(page, 'Save the appointment').press('Enter');
    await expect(page.getByText('The changes are saved.')).toBeVisible();
    await expectScreen(page, 'Request details', mode);
    await button(page, 'Prepare a new Request with these details').press('Enter');
    await expectHeading(page, 'Prepare a Request');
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
