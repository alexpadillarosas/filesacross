/**
 * A whole Request from the Map with nothing but a keyboard (Story 8.3). It goes as far as the program
 * does today, to the download of the record. Story 4.8 goes on with "Right patient".
 */
import { expect, type Browser } from '@playwright/test';
import { confirmAddress } from './deciding';
import { checkCompletely, newOldPractice, newPerson, newPractice, signInAs } from './people';
import { button, field, link, open } from './screens';
import { expectHeading, inEmailTo, secret, STAFF, tabTo } from './steps';
import { aboutPatient, enter, holdRelease, letRelease, pdf } from './uploads';
import { test } from './test';

const BROWSERS = ['running', 'firefox', 'webkit'];
/** The Map asks every 15 seconds, and a busy computer needs some more. */
const SOON = { timeout: 25_000 };

// The trace of a failed test is kept, and would hold signed addresses and what is in the file.
test.use({ trace: 'off' });

/** The Patient, on another device. That one needs no more than a keyboard either. */
async function signOnTablet(browser: Browser, code: string, patient: string) {
  const { context, page } = await open(browser, 'light');
  await page.goto(code);
  await expectHeading(page, 'First, the date of birth');
  await tabTo(page, field(page, 'Date of birth'));
  await page.keyboard.type('23/4/1961');
  await page.keyboard.press('Enter');
  await expectHeading(page, 'Please read this form');
  await tabTo(page, button(page, 'Go on to sign'));
  await page.keyboard.press('Enter');
  await expectHeading(page, 'Is this right?');
  await tabTo(page, button(page, 'Yes, this is right'));
  await page.keyboard.press('Enter');
  await expectHeading(page, 'Your signature');
  await tabTo(page, page.getByRole('radio', { name: 'Draw my signature' }));
  await page.keyboard.press('ArrowDown');
  await tabTo(page, field(page, 'Your full name, as it is on this form'));
  await page.keyboard.type(patient);
  await tabTo(page, page.getByRole('checkbox', { name: 'This is my signature' }));
  await page.keyboard.press('Space');
  await tabTo(page, button(page, 'Sign'));
  await page.keyboard.press('Enter');
  await expectHeading(page, 'Thank you. Please return the tablet.');
  await context.close();
}

test('a whole Request from the Map, with only the keyboard', async ({ browser }, { project }) => {
  test.setTimeout(240_000);
  const label = project.name;
  const practice = newPractice(`Keyed ${label} Clinic`);
  checkCompletely(practice, newPerson(practice, `Opal ${label}`, 'PRACTICE_ADMIN'));
  const staff = newPerson(practice, `Wren ${label}`, 'STAFF');
  const place = `Numbat ${label}`;
  const phone = `025550668${String(BROWSERS.indexOf(label))}`;
  const entry = newOldPractice(practice, staff, place, phone);
  const address = secret(`records.${label}@keyed.example`);
  // Somebody phoned them before. That isn't work on the Map.
  confirmAddress(practice, staff, entry, address);
  const patient = secret(`Keyed Invented-${label}`);
  const { context, page, mistakes } = await open(browser, 'light', {
    viewport: { width: 1366, height: 768 },
  });
  await signInAs(context, staff);
  await page.goto(`${STAFF}/map`);
  context.on('request', (request) => {
    const signature = new URL(request.url()).searchParams.get('X-Amz-Signature');
    if (signature) {
      secret(signature);
    }
  });
  // Nothing below uses anything else of whoever works here.
  const { keyboard } = page;
  const panel = page.locator('[data-panel]');
  const boat = page.locator('[data-boat]');
  const list = (name: string) => page.getByRole('combobox', { name, exact: true });

  await test.step('a new Request, from the empty Map', async () => {
    await expect(page.getByText(/^There is no open Request\./)).toBeVisible();
    await tabTo(page, link(page, 'Request records'));
    await keyboard.press('Enter');
    await expectHeading(page, 'Prepare a Request');
    await tabTo(page, field(page, 'Full name'));
    await keyboard.type(patient);
    await tabTo(page, field(page, 'Date of birth'));
    await keyboard.type(secret('23/4/1961'));
    await tabTo(page, field(page, 'Email address'));
    await keyboard.type(secret(`keyed.${label}@patient.example`));
    await tabTo(page, button(page, 'Choose an Old Practice'));
    await keyboard.press('Enter');
    await expectHeading(page, 'Old Practices');
    await tabTo(page, field(page, 'Name, suburb or phone number'));
    await keyboard.type(place);
    await expect(button(page, `${place}, Dubbo, NSW`)).toBeVisible();
    await tabTo(page, button(page, `${place}, Dubbo, NSW`));
    await keyboard.press('Enter');
    await expectHeading(page, 'Prepare a Request');
    await tabTo(page, button(page, 'Prepare the Request'));
    await keyboard.press('Enter');
    await expect(page.getByRole('status')).toContainText('The Request is prepared.');
  });

  await test.step('it is signed on the tablet', async () => {
    await tabTo(page, link(page, 'Map'));
    await keyboard.press('Enter');
    await expect(boat).toHaveAttribute('data-place', 'before');
    await tabTo(page, boat.getByRole('link'));
    await keyboard.press('Enter');
    await expect(panel.locator('h2').first()).toBeFocused();
    await expect(panel).toContainText(patient);
    await tabTo(page, button(page, 'Practice tablet'));
    const answered = page.waitForResponse((answer) => answer.url().endsWith('/form/code'));
    await keyboard.press('Enter');
    const { address: code } = (await (await answered).json()) as { address: string };
    secret(code.split('=')[1] ?? '');
    await expect(panel.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await signOnTablet(browser, code, patient);
    await expect(panel.getByText('The form is signed.', { exact: true }).first()).toBeVisible(SOON);
    await expect(boat).toContainText('Ready to send', SOON);
    await expect(button(page, 'Save the signed form')).toBeFocused();
  });

  await test.step('the patient is checked, and it is sent', async () => {
    await tabTo(page, list('How did you check the patient?'), 'back');
    await keyboard.type('Photo');
    await tabTo(page, list('Where did you see the photo ID?'));
    await keyboard.type('In');
    await tabTo(page, button(page, 'Record the check of the patient'));
    await keyboard.press('Enter');
    await expect(page.getByText('The check of the patient is recorded.')).toBeFocused();
    const send = button(page, 'Send the Request');
    await expect(send).toBeVisible();
    await tabTo(page, send, 'back');
    await keyboard.press('Enter');
    await expect(boat).toContainText('About to be sent');
    // The boat can know it before the panel has loaded again.
    await expect(button(page, 'Undo')).toBeVisible();
    await tabTo(page, button(page, 'Undo'));
    await keyboard.press('Enter');
    await expect(page.getByText(/^It wasn't sent\./)).toBeVisible();
    await expect(boat).not.toContainText('About to be sent');
    await expect(send).toBeVisible();
    await tabTo(page, send);
    await keyboard.press('Enter');
    await expect(page.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
    await expect(boat).toHaveAttribute('data-place', 'there');
  });

  const visitor = await open(browser, 'light');
  await test.step('the Old Practice opens it', async () => {
    const upload = await inEmailTo(address, /^(https:\S+\/upload#\S+)$/m);
    secret(upload.split('#')[1] ?? '');
    await enter(visitor.page, {
      ...{ request: '', patient, oldPractice: place, address, grant: '', link: upload },
      ...{ reference: '', pack: '' },
    });
    await expect(boat).toContainText('Opened', SOON);
    await expect(panel.getByText('Opened', { exact: true })).toBeVisible();
  });

  await test.step('a note', async () => {
    await tabTo(page, field(page, 'New note'));
    await keyboard.type(secret(`They found the file, ${label}.`));
    await tabTo(page, button(page, 'Save the note'));
    await keyboard.press('Enter');
    await expect(page.getByText('The note is saved.')).toBeVisible();
  });

  const file = secret(`keyed-${label}.pdf`);
  const download = page.getByRole('button', { name: new RegExp(`^Download .*${file}`) });
  await test.step('the record is sent, checked and received', async () => {
    const chooser = visitor.page.waitForEvent('filechooser');
    await button(visitor.page, 'Choose files').press('Enter');
    await (
      await chooser
    ).setFiles({
      name: file,
      mimeType: 'application/pdf',
      buffer: pdf('', aboutPatient(patient)),
    });
    await expect(visitor.page.getByText('1 of 1 file has arrived.')).toBeVisible({
      timeout: 60_000,
    });
    await field(visitor.page, 'Your name').fill(secret(`Ines ${label}`));
    await visitor.page.getByRole('radio', { name: 'Full record' }).press('Space');
    holdRelease(practice.id);
    await field(visitor.page, 'Your name').press('Enter');
    await expect(boat).toContainText('Being checked', SOON);
    await expect(panel.getByText('Being checked', { exact: true })).toBeVisible();
    letRelease(practice.id);
    // The server looks every 30 seconds, and the Map asks a little later.
    await expect(boat).toContainText('Received', { timeout: 120_000 });
    await visitor.context.close();
  });

  await test.step('it is downloaded beside the Map, and from the list', async () => {
    await expect(panel.getByRole('heading', { name: /'s record is here$/ })).toBeVisible();
    await tabTo(page, download, 'back');
    const first = page.waitForEvent('download');
    await keyboard.press('Enter');
    expect((await first).suggestedFilename()).toMatch(/^[2-9A-Z]{3}-[2-9A-Z]{3}-1\.pdf$/);
    await expect(panel.getByText(/^First downloaded on /)).toBeVisible();
    await expect(download).toBeFocused();
    await keyboard.press('Escape');
    await expect(panel).toHaveCount(0);
    expect(page.url()).toBe(`${STAFF}/map`);
    await page.goto(`${STAFF}/requests`);
    const row = page.getByRole('link', { name: new RegExp(patient) });
    await tabTo(page, row);
    await keyboard.press('Enter');
    await expectHeading(page, 'Request');
    await tabTo(page, download);
    const second = page.waitForEvent('download');
    await keyboard.press('Enter');
    await (await second).path();
    await expect(page.getByText('File 1 was downloaded.')).toHaveCount(2);
  });

  await test.step('it is the right patient, beside the Map, and every copy goes', async () => {
    await page.goto(`${STAFF}/map`);
    await tabTo(page, boat.getByRole('link'));
    await keyboard.press('Enter');
    await expect(panel.locator('h2').first()).toBeFocused();
    const yes = panel.getByRole('button', { name: /^Yes, it is / });
    await tabTo(page, yes);
    await keyboard.press('Enter');
    await expect(panel.getByRole('heading', { name: /^Confirm this file is / })).toBeFocused();
    await keyboard.press('Escape');
    // Only the question is closed.
    await expect(yes).toBeFocused();
    await keyboard.press('Enter');
    await tabTo(page, button(page, 'Confirm and delete'));
    await keyboard.press('Enter');
    await expect(panel.getByText(/^Confirmed\. Nobody can start a new download/)).toBeVisible();
    await expect(panel.getByText('Complete', { exact: true }).first()).toBeVisible();
    await expect(panel.getByText(file)).toHaveCount(0);
    await keyboard.press('Escape');
    await expect(panel).toHaveCount(0);
    // It is over, so it has no boat any more.
    await expect(boat).toHaveCount(0, SOON);
  });

  expect(mistakes).toEqual([]);
  await context.close();
});
