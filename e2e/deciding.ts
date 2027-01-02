import { expect, type Browser, type Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { expectAccessible } from './apps';
import {
  checkCompletely,
  newOldPractice,
  newPerson,
  newPractice,
  sign,
  signInAs,
  type Person,
  type Practice,
} from './people';
import { button, expectScreen, link, open, type Mode } from './screens';
import { inDatabase, inEmailTo, secret, STAFF } from './steps';
import { enter, newReference, OPENED } from './uploads';

/** Words of no language, so that nothing else in the Directory looks like them. */
const INVENTED = {
  'chromium light': ['Brimvoxel', 'Dwarpquin'],
  'chromium dark': ['Czelthorp', 'Ghuvrixel'],
  'firefox light': ['Fnordwick', 'Jaxquorin'],
  'firefox dark': ['Klumvesta', 'Mizquarton'],
  'webkit light': ['Pzorgwilde', 'Rhuxvemble'],
  'webkit dark': ['Sklindorve', 'Twuzzophil'],
};

/** Signed for this entry, by a Patient whom somebody checked, and not sent. */
async function newSigned(browser: Browser, practice: Practice, staff: Person, entry: string) {
  const [pack, request] = [randomUUID(), randomUUID()];
  const patient = secret(`Doubled ${staff.name}`);
  const person = `(SELECT id FROM core.person WHERE email = '${staff.email}')`;
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth, patient_email,' +
      ` someone_else_signs, form_id, prepared_by, prepared_at) VALUES ('${pack}', '${practice.id}',` +
      ` '${patient}', '1961-04-23', '${secret(`d.${pack}@patient.example`)}', false,` +
      ` '${randomUUID()}', ${person}, now());` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at) VALUES ('${request}', '${practice.id}', '${pack}', '${entry}',` +
      ` '${newReference()}', 'WAITING_FOR_SIGNATURE', now(), now());` +
      ' INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
      ` VALUES ('${pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', ${person}, now())`,
  );
  await sign(browser, practice.id, pack);
  return { pack, request, patient };
}

/** Somebody called the clinic, so everybody can send to this address. */
export function confirmAddress(practice: Practice, by: Person, entry: string, address: string) {
  inDatabase(
    'INSERT INTO transfers.directory_call (id, practice_id, entry_id, form_id, phone, listing, address,' +
      ' called_by, called_at, ended_at, needs_second, state)' +
      ` SELECT gen_random_uuid(), '${practice.id}', e.id, gen_random_uuid(), e.phone, e.listing,` +
      ` '${address}', p.id, now(), now(), false, 'CONFIRMED' FROM transfers.directory_entry e,` +
      ` core.person p WHERE e.id = '${entry}' AND p.email = '${by.email}';` +
      ` INSERT INTO transfers.directory_address (entry_id, address) VALUES ('${entry}', '${address}')`,
  );
}

/**
 * The Super Admin says that a new entry is the same clinic as an earlier one, and rejects another.
 * Two practices wait for them: the Request of one goes to the entry that stays, and the other one
 * learns that it must choose again. Chrome does it in sign-in.spec.ts and the others in
 * super-admin.spec.ts, because there is only one Super Admin.
 */
export async function decideEntries(browser: Browser, page: Page, mode: Mode, label: string) {
  const [word, other] = INVENTED[label as keyof typeof INVENTED];
  const digit = Object.keys(INVENTED).indexOf(label);
  const sending = newPractice(`Doubling ${label} Clinic`);
  const looking = newPractice(`Repeating ${label} Rooms`);
  const admin = newPerson(sending, `Greta ${label}`, 'PRACTICE_ADMIN');
  checkCompletely(sending, admin);
  checkCompletely(looking, newPerson(looking, `Ivo ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(sending, `Nils ${label}`, 'STAFF');
  const stranger = newPerson(looking, `Petra ${label}`, 'STAFF');
  const phone = `025550441${String(digit)}`;
  const staysName = `${word} Clinic`;
  const goesName = `${word} Medical`;
  const badName = `${other} Rooms`;
  const staying = newOldPractice(sending, admin, staysName, phone);
  const goes = newOldPractice(looking, stranger, goesName, phone, true);
  const bad = newOldPractice(looking, stranger, badName, `025550442${String(digit)}`, true);
  const address = secret(`records.${label.replace(' ', '.')}@doubled.example`);
  confirmAddress(sending, admin, staying, address);
  const signed = await newSigned(browser, sending, staff, goes);
  const lost = await newSigned(browser, looking, stranger, bad);

  // What waits, and one of them.
  await page.goto(STAFF);
  await link(page, 'Old Practices to decide').press('Enter');
  const place = `${goesName}, Dubbo, NSW`;
  await expect(page.getByRole('listitem').filter({ hasText: place })).toContainText(looking.name);
  await expectScreen(page, 'Old Practices to decide', mode);
  await link(page, place).press('Enter');
  await expect(page.getByText('Same phone number and a similar name')).toBeVisible();
  await expect(page.getByText(address)).toBeVisible();
  // Nobody else looked at the web page of the entry that was there first.
  await expect(page.getByText(/^One practice added this entry and also confirmed/)).toBeVisible();
  await expect(page.getByText(/^If the entry that was there first looks false/)).toBeVisible();
  await expectScreen(page, 'Decide about this entry', mode);

  // Each answer is asked again, and nothing is decided yet.
  await button(page, 'Different clinics').press('Enter');
  await expect(page.getByText(`${staysName}, Dubbo, NSW`)).toBeVisible();
  await expectScreen(page, 'Are they different clinics?', mode);
  await button(page, 'Go back without deciding').press('Enter');
  await button(page, `It is the same clinic as ${staysName}, Dubbo, NSW`).press('Enter');
  await expectScreen(page, 'Are they the same clinic?', mode);
  await button(page, 'Yes, the same clinic').press('Enter');
  await expect(page.getByText(/^Open both web pages, and tick this only if/)).toBeVisible();
  await expectAccessible(page);
  await page.getByRole('checkbox').press('Space');
  await button(page, 'Yes, the same clinic').press('Enter');
  await expect(page.getByRole('status')).toHaveText(/^Saved: they are the same clinic\./);
  await expect(
    page.getByText(`This entry is decided: it is the same clinic as ${staysName}, Dubbo.`),
  ).toBeVisible();
  await expectScreen(page, 'Decide about this entry', mode);

  // Staff see both names, and say so once before they send. Nobody signed again.
  const clinic = await open(browser, mode);
  await signInAs(clinic.context, staff);
  await expect(async () => {
    await clinic.page.goto(`${STAFF}/requests/${signed.request}`);
    await expect(clinic.page.getByText('Name on the signed form')).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout: 60_000 });
  await expect(clinic.page.getByText(/^The form names .* the same clinic as/)).toBeVisible();
  await button(clinic.page, 'Send the Request').press('Enter');
  await expect(clinic.page.getByText('Tick this first. Nothing was sent.')).toBeVisible();
  await expectScreen(clinic.page, 'Request', mode);
  await clinic.page.getByRole('checkbox', { name: /^I have seen both names/ }).press('Space');
  await button(clinic.page, 'Send the Request').press('Enter');
  await expect(clinic.page.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
  await clinic.page.goto(`${STAFF}/requests`);
  await expect(clinic.page.getByText(`On the form: ${goesName}`)).toBeVisible();
  await expectScreen(clinic.page, 'All requests', mode);

  // The Old Practice finds its form under the name that was signed.
  const visitor = await open(browser, mode);
  const upload = await inEmailTo(address, /^(https:\S+\/upload#\S+)$/m);
  secret(upload.split('#')[1] ?? '');
  await enter(visitor.page, {
    ...signed,
    ...{ oldPractice: staysName, address, grant: '', link: upload, reference: '' },
  });
  await expect(
    visitor.page.getByText(
      `The form has the name ${goesName}. That is another name for ${staysName}.`,
    ),
  ).toBeVisible();
  await expect(visitor.page.getByRole('heading', { name: OPENED })).toBeVisible();
  await expectAccessible(visitor.page);
  expect(visitor.mistakes).toEqual([]);
  await visitor.context.close();

  // The other one is rejected, and the practice that chose it learns only that.
  await page.goto(`${STAFF}/duplicates/${bad}`);
  await expect(page.getByText('None was found.')).toBeVisible();
  await button(page, 'Accept this clinic').press('Enter');
  await expectScreen(page, 'Accept this clinic?', mode);
  await button(page, 'Go back without deciding').press('Enter');
  await button(page, 'Reject the new entry').press('Enter');
  await expectScreen(page, 'Reject this entry?', mode);
  await button(page, 'Yes, reject it').press('Enter');
  await expect(page.getByRole('status')).toHaveText('Saved: the entry is rejected.');
  await signInAs(clinic.context, stranger);
  await clinic.page.goto(`${STAFF}/requests/${lost.request}`);
  await expect(
    clinic.page.getByText(/FilesAcross couldn't accept this clinic's entry/).first(),
  ).toBeVisible();
  await expect(button(clinic.page, 'Send the Request')).toHaveCount(0);
  await expectScreen(clinic.page, 'Request', mode);
  expect(clinic.mistakes).toEqual([]);
  await clinic.context.close();
}
