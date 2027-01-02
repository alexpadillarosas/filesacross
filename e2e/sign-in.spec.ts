import { expect, test, type Browser, type BrowserContext, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { codeOf, untilCodeLasts } from './authenticator';
import { decideAddresses } from './changing';
import { decideEntries } from './deciding';
import { helpPractices } from './helping';
import {
  expectHeading,
  expectOnlyRefusals,
  inDatabase,
  inEmailTo,
  invitationFor,
  newLink,
  resetLinkFor,
  secret,
  STAFF,
  SUPER_ADMIN as EMAIL,
} from './steps';
import { addAnAddress } from './publicPages';
import { stopPractices } from './stopping';
import { findWhatIsStuck } from './supporting';

/** Lets the sessions of the Super Admin end soon, as if they had been open for hours. */
function endSessionsIn(seconds: number) {
  inDatabase(
    `UPDATE core.session SET expires_at = now() + interval '${String(seconds)} seconds'` +
      ' WHERE practice_id IS NULL',
  );
}

type Role = 'textbox' | 'button' | 'checkbox' | 'link' | 'combobox';

/** Moves with the Tab key only, as a person without a mouse. */
async function tabTo(page: Page, role: Role, name: string) {
  const wanted = page.getByRole(role, { name, exact: true });
  // Once through the whole page, also when the browser itself takes a turn. Counted again each time,
  // because a list can arrive meanwhile. In one question, because this test presses Tab a thousand times.
  for (let presses = 0, places = 0; presses < places + 5; presses++) {
    await page.keyboard.press('Tab');
    const found = await wanted.evaluate((element) => ({
      isReached: element === document.activeElement,
      places: document.querySelectorAll('a, button, input, select, textarea, summary, [tabindex]')
        .length,
    }));
    if (found.isReached) {
      return;
    }
    places = found.places;
  }
  throw new Error(`The Tab key doesn't reach "${name}"`);
}
async function fill(page: Page, name: string, text: string) {
  await tabTo(page, 'textbox', name);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(text);
}
async function press(page: Page, name: string, role: Role = 'button') {
  await tabTo(page, role, name);
  await page.keyboard.press(role === 'checkbox' ? 'Space' : 'Enter');
}
async function fillIn(page: Page, password: string) {
  await fill(page, 'Email address', EMAIL);
  await fill(page, 'Password', password);
}
async function signIn(page: Page, password: string, code: string) {
  await fillIn(page, password);
  await fill(page, '6-digit code', secret(code));
  await page.keyboard.press('Enter');
}
async function signOut(page: Page) {
  await press(page, 'Sign out');
  await expectHeading(page, 'Sign in');
}

/** The new codes are on the screen. Reads them, and says that they are saved. */
async function saveCodes(page: Page): Promise<string[]> {
  await expect(page.getByRole('listitem')).toHaveCount(10);
  await expectAccessible(page);
  const codes = await page.getByRole('listitem').allInnerTexts();
  for (const code of codes) {
    expect(code).toMatch(/^([A-Z2-7]{4}-){5}[A-Z2-7]{4}$/);
    secret(code);
    secret(code.replaceAll('-', ''));
  }
  await press(page, 'Continue');
  await expect(page.getByRole('alert').first()).toContainText('Save the codes first');
  await expectAccessible(page);
  await press(page, 'I have saved these codes', 'checkbox');
  await expect(page.getByRole('checkbox')).toBeChecked();
  await press(page, 'Continue');
  await expect(page.getByRole('listitem')).toHaveCount(0);
  return codes;
}

/** Two practices of one company, from an ABN with a mistake to the warning that it is in use. */
async function addPractices(page: Page, scheme: string, abn: string) {
  const [first, second] = [secret(`Invented ${scheme} Clinic`), secret(`Invented ${scheme} Rooms`)];
  const grouped = secret(abn);
  const digits = secret(abn.replaceAll(' ', ''));
  await press(page, 'Practices', 'link');
  await expectHeading(page, 'Practices');
  await expect(page.getByRole('button', { name: 'Add a practice' })).toBeVisible();
  await expectAccessible(page);

  await press(page, 'Add a practice');
  await expectHeading(page, 'Add a practice');
  await expectAccessible(page);
  await fill(page, 'Name of the practice', first);
  // The first two digits are swapped.
  await fill(page, 'ABN', secret(`${digits.charAt(1)}${digits.charAt(0)}${digits.slice(2)}`));
  await page.keyboard.press('Enter');
  await expect(page.getByText('This is not a real ABN')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'ABN' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(grouped);
  await page.keyboard.press('Enter');
  await expect(page.getByRole('status')).toHaveText(`${first} was added.`);
  const added = page.getByRole('listitem').filter({ hasText: first });
  await expect(added).toContainText(`ABN ${grouped}`);
  await expect(added).toContainText('Not checked yet');
  await expect(added).toContainText('Record transfers: on');
  await expectAccessible(page);

  await press(page, 'Add a practice');
  await expectHeading(page, 'Add a practice');
  await fill(page, 'Name of the practice', second);
  await fill(page, 'ABN', digits);
  await page.keyboard.press('Enter');
  await expect(page.getByRole('alert')).toContainText(`already has the same ABN: ${first}.`);
  await expect(page.getByRole('alert')).toBeFocused();
  await expectAccessible(page);
  await press(page, 'Add it with the same ABN');
  await expect(page.getByRole('status')).toHaveText(`${second} was added.`);
  await expect(page.getByRole('listitem').filter({ hasText: `Invented ${scheme}` })).toHaveCount(2);
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** A time of the practice itself, and back to the one of FilesAcross. */
async function changeTimes(page: Page) {
  await press(page, 'Times and limits', 'link');
  await expectHeading(page, 'Times and limits');
  const name = 'Time to undo sending';
  await expect(page.getByRole('heading', { name })).toBeVisible();
  await expectAccessible(page);
  await press(page, `Change: ${name}`);
  await fill(page, 'New time in seconds', '61');
  await page.keyboard.press('Enter');
  await expect(page.getByText(/^Nothing was saved. Enter a whole number from/)).toBeVisible();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type('20');
  await page.keyboard.press('Enter');
  await expect(page.getByText('Saved. The value is 20 seconds now.')).toBeFocused();
  await expect(page.getByText('Chosen by your practice')).toBeVisible();
  await expectAccessible(page);
  await press(page, `Change: ${name}`);
  await expect(page.getByText('From 10 seconds (standard) to 20 seconds')).toBeVisible();
  await press(page, 'Use the standard value: 10 seconds', 'checkbox');
  await press(page, 'Save this value');
  await expect(page.getByText('Saved. The value is 10 seconds now.')).toBeFocused();
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** What the Super Admin changes for all practices, and back to the standard. */
async function changeForAll(page: Page) {
  await press(page, 'Settings', 'link');
  await expectHeading(page, 'Settings');
  const setting = 'Invitations from one practice within 24 hours';
  await expect(page.getByRole('heading', { name: setting })).toBeVisible();
  await expectAccessible(page);
  await fill(page, 'Search the settings', 'invitations');
  await press(page, `Change: ${setting}`);
  await fill(page, 'New number', '200');
  await page.keyboard.press('Enter');
  await expect(page.getByText('Saved. The value is 200 now.')).toBeFocused();
  await press(page, `Change: ${setting}`);
  await expect(page.getByRole('checkbox', { name: /^Use the standard value/ })).toBeVisible();
  await expectAccessible(page);
  await tabTo(page, 'checkbox', 'Use the standard value: 30');
  await page.keyboard.press('Space');
  await press(page, 'Save this value');
  await expect(page.getByText('Saved. The value is 30 now.')).toBeFocused();
  await press(page, 'Back to Home', 'link');

  await press(page, 'Words of the emails', 'link');
  await expectHeading(page, 'Words of the emails');
  const email = "A stored file isn't what it was";
  await expect(page.getByRole('heading', { name: email })).toBeVisible();
  await expectAccessible(page);
  await press(page, `Change: ${email}`);
  await fill(page, 'Subject', 'Look at www.elsewhere.example');
  await page.keyboard.press('Enter');
  await expect(page.getByText(/^This looks like a web or email address/)).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Subject', exact: true })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type('Look at this file');
  await page.keyboard.press('Enter');
  const preview = page.getByRole('region', { name: 'This is how the email looks' });
  await expect(preview).toBeFocused();
  await expect(preview).toContainText('Look at this file');
  await expectAccessible(page);
  await press(page, 'Save these words');
  await expect(page.getByText(/^Saved. Emails that are made from now on/)).toBeFocused();
  await expect(page.getByText('Changed by the Super Admin')).toBeVisible();
  await press(page, `Change: ${email}`);
  await press(page, 'Fill in the standard words');
  await press(page, 'Check it and show the email');
  await expect(preview).toBeFocused();
  await press(page, 'Save these words');
  await expect(page.getByText(/^Saved. Emails that are made from now on/)).toBeFocused();
  await expect(page.getByText('Changed by the Super Admin')).toHaveCount(0);
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** Every step of the settings of a practice, as its new Practice Admin does them. */
async function fillInSettings(page: Page, scheme: 'light' | 'dark') {
  const inbox = secret(`${scheme}.replies@clinic.example`);
  await press(page, 'Practice settings', 'link');
  await expectHeading(page, 'Practice settings');
  await expect(page.getByText('6 things are still missing')).toBeVisible();
  await expect(page.getByText('How it looks with our colour')).toBeVisible();
  await expectAccessible(page);

  await fill(page, 'Listed phone number', secret('5550 1234'));
  await page.keyboard.press('Enter');
  await expect(page.getByText('This is not a complete Australian phone number')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Listed phone number' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(secret('+61 2 5550 1234'));
  await page.keyboard.press('Enter');
  await expect(page.getByText('The details are saved.')).toBeVisible();

  // Left unfinished, and still there.
  await page.reload();
  await expect(page.getByRole('textbox', { name: 'Listed phone number' })).toHaveValue(
    secret('(02) 5550 1234'),
  );
  await expect(page.getByText('5 things are still missing')).toBeVisible();
  await fill(page, 'Practice software', 'Invented Software');
  await tabTo(page, 'combobox', 'State or territory');
  await page.keyboard.type('Queensland');
  const zone = page.getByRole('combobox', { name: 'Time zone' });
  await expect(zone).toHaveValue('Australia/Brisbane');
  await tabTo(page, 'combobox', 'Time zone');
  await page.keyboard.type('Whitsunday');
  await expect(zone).toHaveValue('Australia/Lindeman');

  // LOW_CONTRAST. Both previews are always there, and the check reads every text in them.
  const shadeIn = (mode: string) =>
    page
      .locator(`[data-preview=${mode}] p`)
      .last()
      .evaluate((element) => getComputedStyle(element).backgroundColor);
  for (const colour of ['#ffffff', '#808080', '#000000', '#ffff00']) {
    await fill(page, 'Colour', colour);
    expect(await shadeIn('light')).not.toBe(await shadeIn('dark'));
    await expectAccessible(page);
  }
  expect(await shadeIn('dark')).toBe('rgb(255, 255, 0)');
  await page.keyboard.press('Enter');
  await expect(page.getByText('The details are saved.')).toBeVisible();
  await expect(page.getByText('1 thing is still missing')).toBeVisible();

  await fill(page, 'Email address of the Reply Inbox', inbox);
  await page.keyboard.press('Enter');
  await expect(page.getByText(`A code is on its way to ${inbox}.`)).toBeFocused();
  await expectAccessible(page);
  const code = secret(await inEmailTo(inbox, /^Your code is (\d{6})$/m));
  await fill(page, 'Code from the email', code === '000000' ? '000001' : '000000');
  await page.keyboard.press('Enter');
  await expect(page.getByText('This code is wrong.')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Code from the email' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(code);
  await page.keyboard.press('Enter');
  await expect(page.getByText(`${inbox} is your Reply Inbox now.`)).toBeFocused();
  await expect(page.getByText('Everything is filled in.')).toBeVisible();
  await expectAccessible(page);

  // Another one, closed and then given up. The one in use stays.
  const other = secret(`${scheme}.desk@clinic.example`);
  await press(page, 'Use another address');
  await expect(page.getByRole('textbox', { name: 'Email address' })).toBeFocused();
  await expectAccessible(page);
  await press(page, 'Close without changing it');
  await expect(page.getByRole('button', { name: 'Use another address' })).toBeFocused();
  await page.keyboard.press('Enter');
  await page.keyboard.type(other);
  await page.keyboard.press('Enter');
  await expect(page.getByText(`A code is on its way to ${other}.`)).toBeFocused();
  await press(page, 'Give up this address');
  await expect(page.getByText(`${other} is given up.`)).toBeFocused();
  await expect(page.getByText(`In use: ${inbox}`)).toBeVisible();
  await expectAccessible(page);
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** On the page of an invitation or a reset: a password, an app and the recovery codes. */
async function finishSetUp(guest: Page, practice: string, password: string): Promise<string> {
  const key = secret((await guest.locator('code').innerText()).replace(/\s/g, ''));
  await untilCodeLasts();
  await fill(guest, 'New password', password);
  // The code from before, so that the current one is still unused.
  await fill(guest, '6-digit code', secret(codeOf(key, 1)));
  await guest.keyboard.press('Enter');
  await expectHeading(guest, 'Save your recovery codes');
  await expect(guest.locator('body')).not.toContainText(practice);
  await press(guest, 'Show my codes');
  await saveCodes(guest);
  await expectHeading(guest, 'Home');
  await expect(guest.getByRole('heading', { name: practice })).toBeVisible();
  return key;
}

/** The person who was reset is signed out, and sets up everything again with the link. */
async function setUpAgain(guest: Page, email: string, practice: string, password: string) {
  await expectHeading(guest, 'Sign in');
  const link = await resetLinkFor(email);
  await guest.goto(link);
  await expectHeading(guest, 'Set up your sign-in again');
  await expect(guest.getByText(`For ${email}`)).toBeVisible();
  expect(guest.url()).toBe(`${STAFF}/reset`);
  await expectAccessible(guest);
  await finishSetUp(guest, practice, password);
  await guest.goto(link);
  await expect(guest.getByRole('status')).toContainText("This link can't be used");
  await expect(guest.locator('body')).not.toContainText(email);
  await expectAccessible(guest);
  await guest.goto(STAFF);
  await expectHeading(guest, 'Home');
}

/** A signed-in person chooses another password. */
async function changePassword(page: Page, key: string, before: string, after: string) {
  await press(page, 'Account security', 'link');
  await expectHeading(page, 'Account security');
  await press(page, 'Change my password');
  await expectHeading(page, 'Change your password');
  await expectAccessible(page);
  await fill(page, 'Password that you use now', before);
  await fill(page, 'New password', 'too short');
  await untilCodeLasts();
  await fill(page, '6-digit code', secret(codeOf(key)));
  await page.keyboard.press('Enter');
  await expect(page.getByText('too short')).toBeVisible();
  await expectAccessible(page);
  await fill(page, 'New password', after);
  await page.keyboard.press('Enter');
  await expectHeading(page, 'Account security');
  await expect(page.getByRole('status')).toContainText('Your password is changed');
  await expectAccessible(page);
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** The Super Admin resets a Practice Admin, after a call to the number that was checked. */
async function resetPracticeAdmin(page: Page, practice: string, name: string) {
  await press(page, `People of ${practice}`, 'link');
  await expectHeading(page, 'People');
  await expect(page.getByRole('listitem').filter({ hasText: name })).toBeVisible();
  await press(page, `Reset the sign-in: ${name}`);
  await expectHeading(page, 'Reset the sign-in of a Practice Admin');
  await expect(page.getByText('call (02) 5550 1234 and ask')).toBeVisible();
  await expect(page.getByText('a sign that somebody has taken over')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Reset the sign-in' })).toHaveCount(0);
  await expectAccessible(page);
  // The listed number of now, which nobody has checked.
  await fill(page, 'Number that you called', secret('02 5550 5678'));
  const confirmed = 'Somebody at the practice confirmed that this person needs the reset';
  await press(page, confirmed, 'checkbox');
  await press(page, 'Record the call');
  await expect(page.getByText('so the call proves nothing')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Number that you called' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type('02 5550 1234');
  await page.keyboard.press('Enter');
  await expect(page.getByText('The call is recorded.')).toBeFocused();
  await expectAccessible(page);
  await press(page, 'Reset the sign-in');
  await expect(page.getByRole('status')).toContainText(`The sign-in of ${name} is reset.`);
  await expect(page.getByRole('listitem').filter({ hasText: name })).toContainText(
    'Sign-in reset, waiting for the person',
  );
  await expectAccessible(page);
  await press(page, 'Back to the practices', 'link');
  await expectHeading(page, 'Practices');
}

/** What a Practice Admin does with the people of the practice, while one of them looks. */
async function manageStaff(
  page: Page,
  browser: Browser,
  scheme: 'light' | 'dark',
  ownName: string,
) {
  const name = secret(`Lee ${scheme} Colleague`);
  const email = secret(`${scheme}.colleague@clinic.example`);
  await press(page, 'People', 'link');
  await expectHeading(page, 'People');
  await expect(page.getByRole('listitem')).toContainText('Practice Admin (you)');
  await expectAccessible(page);

  // LAST_ADMIN: neither another role nor leaving.
  await press(page, `Change or remove: ${ownName}`);
  await expectHeading(page, 'Change a person');
  await expectAccessible(page);
  await press(page, 'Change the role to Staff');
  await expectHeading(page, 'Change your role to Staff?');
  await expectAccessible(page);
  await press(page, 'Change my role to Staff');
  await expect(page.getByRole('alert')).toContainText('always has two Practice Admins');
  await expect(page.getByRole('alert')).toBeFocused();
  await expectAccessible(page);
  await press(page, 'Keep, and go back to the people');
  await press(page, `Change or remove: ${ownName}`);
  await press(page, 'Remove from the practice');
  await expectHeading(page, 'Remove yourself?');
  await expectAccessible(page);
  await press(page, 'Remove myself');
  await expect(page.getByRole('alert')).toContainText('always has two Practice Admins');
  await press(page, 'Keep, and go back to the people');
  await expectHeading(page, 'People');

  await press(page, 'Invite somebody');
  await expectHeading(page, 'Invite somebody');
  await expectAccessible(page);
  await press(page, 'Send the invitation');
  await expect(page.getByText('Fill in the name of the person.')).toBeVisible();
  await expect(page.getByText('This is not a complete email address.')).toBeVisible();
  await expect(page.getByText('Choose the role of the person.')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Name of the person' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.type(name);
  // The Super Admin has this one, in no practice at all.
  await fill(page, 'Email address', EMAIL);
  await tabTo(page, 'combobox', 'Role');
  await page.keyboard.type('Staff');
  await press(page, 'Send the invitation');
  await expect(page.getByText('Ask the person for a different address.')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Email address' })).toBeFocused();
  await expectAccessible(page);
  await fill(page, 'Email address', email);
  await page.keyboard.press('Enter');
  await expect(page.getByRole('status')).toHaveText(`The invitation for ${email} is on its way.`);
  const listed = page.getByRole('listitem').filter({ hasText: name });
  await expect(listed).toContainText('Staff');
  await expect(listed).toContainText('Invited, waiting for the person');
  await expectAccessible(page);

  const colleagues = await browser.newContext({ colorScheme: scheme });
  const colleague = await colleagues.newPage();
  const complaints: string[] = [];
  colleague.on('console', (message) => complaints.push(message.text()));
  colleague.on('pageerror', (error) => complaints.push(error.message));
  await colleague.goto(await invitationFor(email));
  await expectHeading(colleague, 'Join FilesAcross');
  const practice = `Invented ${scheme} Clinic`;
  const password = secret(`third ${scheme} password`);
  const key = await finishSetUp(colleague, practice, password);
  const peopleLink = colleague.getByRole('link', { name: 'People' });
  await expect(peopleLink).toHaveCount(0);

  await page.reload();
  await expect(listed).toContainText('Joined');
  await changePassword(colleague, key, password, secret(`fourth ${scheme} password`));

  // A question first, then everything of the earlier sign-in ends at once.
  await press(page, `Change or remove: ${name}`);
  await press(page, 'Reset the sign-in');
  await expectHeading(page, 'Reset this sign-in?');
  await expectAccessible(page);
  await press(page, 'Reset the sign-in');
  await expect(page.getByRole('status')).toContainText(`The sign-in of ${name} is reset.`);
  await expect(listed).toContainText('Sign-in reset, waiting for the person');
  await press(page, `Change or remove: ${name}`);
  await expect(page.getByText('The email with the link')).toBeVisible();
  await expectAccessible(page);
  await press(page, 'Send another link to set up the sign-in');
  await expectHeading(page, 'Send another link?');
  await expectAccessible(page);
  await press(page, 'Back to the people');
  await setUpAgain(colleague, email, practice, secret(`fifth ${scheme} password`));
  await page.reload();
  await expect(listed).toContainText('Joined');

  // The role counts at once, and the page of the other person follows by itself.
  await press(page, `Change or remove: ${name}`);
  await press(page, 'Make this person a Practice Admin');
  await expect(page.getByRole('status')).toHaveText(`${name} is a Practice Admin now.`);
  await expect(peopleLink).toBeVisible({ timeout: 10_000 });
  await press(colleague, 'People', 'link');
  await expectHeading(colleague, 'People');
  await press(page, `Change or remove: ${name}`);
  await press(page, 'Change the role to Staff');
  await expect(page.getByRole('status')).toHaveText(`${name} is Staff now.`);
  await expectHeading(colleague, 'Home');

  // Making somebody Staff is no way around the call that a Practice Admin needs.
  await press(page, `Change or remove: ${name}`);
  await expect(page.getByText('was a Practice Admin within the last 7 days')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Reset the sign-in' })).toHaveCount(0);
  await expectAccessible(page);
  await press(page, 'Back to the people');

  await press(page, `Change or remove: ${name}`);
  await press(page, 'Remove from the practice');
  await expectHeading(page, 'Remove this person?');
  await expectAccessible(page);
  await press(page, 'Remove this person');
  await expect(page.getByRole('status')).toHaveText(
    `${name} doesn't belong to the practice any more.`,
  );
  await expect(listed).toHaveCount(0);
  await expectAccessible(page);
  await expectHeading(colleague, 'Sign in');
  expectOnlyRefusals(complaints);
  await colleagues.close();

  // The same address can be invited again, and taken back.
  await press(page, 'Invite somebody');
  await fill(page, 'Name of the person', name);
  await fill(page, 'Email address', email);
  await tabTo(page, 'combobox', 'Role');
  await page.keyboard.type('Practice Admin');
  await press(page, 'Send the invitation');
  await expect(listed).toContainText('Practice Admin');
  await press(page, `Send again or cancel: ${name}`);
  await expectHeading(page, 'Change an invitation');
  await press(page, 'Cancel this invitation');
  await expect(page.getByRole('status')).toHaveText(`The invitation for ${name} is cancelled.`);
  await expect(listed).toHaveCount(0);
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** From the list of practices to a Practice Admin who joined, in another browser. */
async function inviteAndJoin(page: Page, browser: Browser, scheme: 'light' | 'dark') {
  const practice = `Invented ${scheme} Clinic`;
  const name = secret(`Kim ${scheme} Guest`);
  const wrong = secret(`${scheme}.wrong@clinic.example`);
  const right = secret(`${scheme}.right@clinic.example`);
  await press(page, 'Practices', 'link');
  await expect(page.getByRole('link', { name: `People of ${practice}` })).toBeVisible();
  await press(page, `People of ${practice}`, 'link');
  await expectHeading(page, 'People');
  await expect(page.getByText('Nobody belongs to this practice yet')).toBeVisible();
  await expectAccessible(page);

  await press(page, 'Invite a Practice Admin');
  await expectHeading(page, 'Invite a Practice Admin');
  await fill(page, 'Name of the person', name);
  await fill(page, 'Email address', EMAIL);
  await page.keyboard.press('Enter');
  await expect(page.getByText('One address belongs to one practice')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Email address' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(wrong);
  await page.keyboard.press('Enter');
  await expect(page.getByRole('status')).toHaveText(`The invitation for ${wrong} is on its way.`);
  await expect(page.getByRole('listitem')).toContainText('Invited, waiting for the person');
  await expectAccessible(page);

  // What the email provider reports, which no computer without AWS can do.
  const dead = await invitationFor(wrong);
  await expect(() => {
    inDatabase(
      "DO $$ BEGIN UPDATE core.email SET report = 'NO_MAILBOX' WHERE state = 'SENT'" +
        ` AND invitation_id = (SELECT id FROM core.invitation WHERE email = '${wrong}');` +
        " IF NOT FOUND THEN RAISE 'not sent yet'; END IF; END $$",
    );
  }).toPass({ timeout: 10_000 });
  await page.reload();
  await expect(page.getByRole('listitem')).toContainText('Email: came back, no such mailbox');
  await expectAccessible(page);
  await press(page, `Send again or cancel: ${name}`);
  await expectHeading(page, 'Change an invitation');
  await expectAccessible(page);
  await fill(page, 'Email address', right);
  await page.keyboard.press('Enter');
  await expect(page.getByRole('status')).toHaveText(`The invitation for ${right} is on its way.`);

  const guests = await browser.newContext({ colorScheme: scheme });
  const guest = await guests.newPage();
  const complaints: string[] = [];
  guest.on('console', (message) => complaints.push(message.text()));
  guest.on('pageerror', (error) => complaints.push(error.message));
  await guest.goto(dead);
  await expect(guest.getByRole('status')).toContainText("This invitation can't be used");
  await expect(guest.locator('body')).not.toContainText(name);
  await expect(guest.locator('body')).not.toContainText(practice);
  await expectAccessible(guest);

  await guest.goto(await invitationFor(right));
  await expectHeading(guest, 'Join FilesAcross');
  await expect(guest.getByText(`For ${right}`)).toBeVisible();
  expect(guest.url()).toBe(`${STAFF}/join`);
  await expectAccessible(guest);
  await finishSetUp(guest, practice, secret(`another ${scheme} password`));
  await expect(guest.getByRole('link', { name: 'Practices', exact: true })).toHaveCount(0);
  await expectAccessible(guest);
  await fillInSettings(guest, scheme);

  await page.reload();
  await expect(page.getByRole('listitem')).toContainText('Joined');
  await press(page, 'Back to the practices', 'link');
  await expectHeading(page, 'Practices');
  await checkPractice(page, scheme, name);
  await manageStaff(guest, browser, scheme, name);

  // A checked detail changes: the practice sees why it can't send, and the Super Admin is told.
  await press(guest, 'Practice settings', 'link');
  await expect(guest.getByText('We have checked your practice.')).toBeVisible();
  await expectAccessible(guest);
  await fill(guest, 'Listed phone number', secret('02 5550 5678'));
  await guest.keyboard.press('Enter');
  await expect(guest.getByText('the listed phone number changed since')).toBeVisible();
  await expectAccessible(guest);
  await press(guest, 'Back to Home', 'link');
  await expect(guest.getByText("Your practice can't send at the moment.")).toBeVisible();
  await expectAccessible(guest);
  await changeTimes(guest);
  await resetPracticeAdmin(page, practice, name);
  await setUpAgain(guest, right, practice, secret(`sixth ${scheme} password`));
  expectOnlyRefusals(complaints);
  await guests.close();
  expect(await inEmailTo(EMAIL, new RegExp(`^Somebody at (${practice}) changed`, 'm'))).toBe(
    practice,
  );

  await page.reload();
  const listed = page.getByRole('listitem').filter({ hasText: practice });
  await expect(listed).toContainText("so it can't send until you check it again.");
  await expect(listed).toContainText('Ready to check');
  await expectAccessible(page);
  await press(page, `Checks of ${practice}`, 'link');
  await expect(page.getByText('Checked before: (02) 5550 1234')).toBeVisible();
  await expectAccessible(page);
  await press(page, 'Back to the practices', 'link');
  await expectHeading(page, 'Practices');
  await press(page, 'Back to Home', 'link');
  await expectHeading(page, 'Home');
}

/** The three checks, from the list and back to it. */
async function checkPractice(page: Page, scheme: string, person: string) {
  const practice = `Invented ${scheme} Clinic`;
  const listed = page.getByRole('listitem').filter({ hasText: practice });
  await expect(listed).toContainText('Ready to check');
  await press(page, `Checks of ${practice}`, 'link');
  await expectHeading(page, 'Checks of a practice');
  await expect(page.getByText('What you check')).toBeVisible();
  await expectAccessible(page);

  await fill(page, 'Name in the register', secret(`Invented ${scheme} Pty Ltd`));
  await page.keyboard.press('Enter');
  const abnTick = `The ABN is active and belongs to ${practice}`;
  await expect(page.getByRole('checkbox', { name: abnTick })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('Space');
  await press(page, 'Record the ABN check');
  await expect(page.getByText('This check is recorded.')).toBeFocused();

  await fill(page, 'Address of the page', `https://listing.example/${scheme}`);
  await press(page, `The page shows ${practice} with the number (02) 5550 1234`, 'checkbox');
  await press(page, 'Record the listing check');
  await expect(page.getByText('This check is recorded.')).toBeFocused();
  await expect(page.getByRole('link', { name: 'Open the listing in a new tab' })).toBeVisible();

  await fill(page, 'Number that you called', secret('02 5550 9999'));
  await tabTo(page, 'combobox', 'Practice Admin whom they confirmed');
  await page.keyboard.type(person);
  await press(page, 'The practice confirmed that this person is its Practice Admin', 'checkbox');
  await press(
    page,
    `The practice confirmed ${scheme}.replies@clinic.example as its Reply Inbox`,
    'checkbox',
  );
  await press(page, 'Record the call');
  await expect(page.getByText('This is not the listed phone number')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Number that you called' })).toBeFocused();
  await expectAccessible(page);
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type(secret('+61 2 5550 1234'));
  await page.keyboard.press('Enter');
  await expect(page.getByText('so the practice is checked now.')).toBeFocused();
  await expectAccessible(page);

  await press(page, 'Correct the ABN check');
  await expect(page.getByRole('textbox', { name: 'Name in the register' })).toHaveValue(
    `Invented ${scheme} Pty Ltd`,
  );
  await expectAccessible(page);
  await press(page, 'Close the ABN check without changing it');
  await press(page, 'Back to the practices', 'link');
  await expectHeading(page, 'Practices');
  await expect(listed).toContainText('Phone call:');
  await expect(listed.getByText('Checked', { exact: true })).toBeVisible();
  await expectAccessible(page);
}

/** The value of a cookie that no script can read. */
async function cookieOf(context: BrowserContext, name: string) {
  const cookie = (await context.cookies()).find((one) => one.name === name);
  expect(cookie).toMatchObject({ httpOnly: true, secure: true, sameSite: 'Strict' });
  if (!cookie) {
    throw new Error(`There is no cookie ${name}`);
  }
  secret(cookie.value);
  return cookie;
}

// One after the other, because there is only one Super Admin.
test.describe.configure({ mode: 'serial' });
let usedLink = '';

for (const [colorScheme, option, abn] of [
  ['light', [], '47 999 999 901'],
  ['dark', ['--reset'], '28 999 999 902'],
] as const) {
  test(`every step of an account by keyboard in ${colorScheme}`, async ({
    page,
    context,
    browser,
  }) => {
    test.setTimeout(540_000);
    const complaints: string[] = [];
    page.on('console', (message) => complaints.push(message.text()));
    page.on('pageerror', (error) => complaints.push(error.message));
    await page.emulateMedia({ colorScheme });
    const password = secret(`an invented ${colorScheme} password`);

    const link = newLink(...option);
    await page.goto(link);
    await expect(page.getByText(`For ${EMAIL}`)).toBeVisible();
    expect(page.url()).toBe(`${STAFF}/set-up`);
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectAccessible(page);
    const key = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    expect(key).toMatch(/^[A-Z2-7]{32}$/);

    // The code from before, so that the current one is still unused for the sign-in.
    await untilCodeLasts();
    await fill(page, 'New password', 'too short');
    await fill(page, '6-digit code', secret(codeOf(key, 1)));
    await page.keyboard.press('Enter');
    await expect(page.getByRole('alert')).toContainText('too short');
    await expectAccessible(page);
    await fill(page, 'New password', password);
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Save your recovery codes');
    usedLink = link;
    await expectAccessible(page);
    await press(page, 'Show my codes');
    const [firstCode = ''] = await saveCodes(page);
    await expectHeading(page, 'Home');
    await signOut(page);

    await expectAccessible(page);
    await signIn(page, secret('another invented password'), codeOf(key));
    await expect(page.getByRole('alert')).toContainText("can't be used to sign in");
    await expectAccessible(page);
    await press(page, 'Remember this computer', 'checkbox');
    await signIn(page, password, codeOf(key));
    await expectHeading(page, 'Home');
    await expectAccessible(page);

    // Another tab has the same session, and the cookie is out of reach for scripts.
    const second = await context.newPage();
    await second.goto(STAFF);
    await expectHeading(second, 'Home');
    expect(await page.evaluate(() => document.cookie)).toBe('');
    const cookie = await cookieOf(context, '__Host-session');
    expect(cookie.expires).toBe(-1);
    const computer = await cookieOf(context, '__Host-computer');
    const days = (computer.expires - Date.now() / 1000) / (24 * 60 * 60);
    expect(days).toBeGreaterThan(6.9);
    expect(days).toBeLessThanOrEqual(7);
    expect(await context.cookies()).toHaveLength(2);

    // One more page in the history, so that the Back button has somewhere to go.
    await page.goto(`${STAFF}/set-up`);
    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await signOut(page);
    await expectHeading(second, 'Sign in');
    expect((await context.cookies()).map(({ name }) => name)).toEqual(['__Host-computer']);

    // None of the ways back shows a signed-in screen.
    for (let i = 0; i < 2; i++) {
      await page.goBack();
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(/./);
      await expect(page.getByRole('button', { name: 'Sign out' })).toHaveCount(0);
    }
    // The old cookie opens nothing.
    await context.addCookies([cookie]);
    await second.goto(STAFF);
    await expectHeading(second, 'Sign in');

    // This computer is remembered, so there is no code to fill in.
    await page.goto(STAFF);
    await expect(page.getByText('This computer is remembered')).toBeVisible();
    await expect(page.getByLabel('6-digit code')).toHaveCount(0);
    await expectAccessible(page);
    await fillIn(page, password);
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Home');
    expect((await cookieOf(context, '__Host-computer')).value).not.toBe(computer.value);
    await signOut(page);

    // A lost phone: a recovery code, then a new app and new codes. No computer stays remembered.
    await press(page, 'I lost my phone: use a recovery code');
    await expectAccessible(page);
    await fillIn(page, password);
    await fill(page, 'Recovery code', firstCode.toLowerCase());
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Connect a new authenticator app');
    await expectAccessible(page);
    await press(page, 'Show the key');
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectAccessible(page);
    const newKey = secret((await page.locator('code').innerText()).replace(/\s/g, ''));
    expect(newKey).not.toBe(key);
    await untilCodeLasts();
    await fill(page, '6-digit code', secret(codeOf(newKey, 1)));
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Save your recovery codes');
    await press(page, 'Show my codes');
    const [oldCode = ''] = await saveCodes(page);
    await expectHeading(page, 'Home');

    // New codes, and all computers forgotten.
    await press(page, 'Account security', 'link');
    await expectHeading(page, 'Account security');
    await expectAccessible(page);
    await fill(page, 'Password', password);
    await fill(page, '6-digit code', secret(codeOf(newKey)));
    await page.keyboard.press('Enter');
    await expectHeading(page, 'Save your recovery codes');
    await saveCodes(page);
    await expectHeading(page, 'Account security');
    await expect(page.getByRole('status')).toContainText('Your new codes are saved');
    await expectAccessible(page);
    await press(page, 'Forget all my computers');
    await expect(page.getByText('All computers are forgotten')).toBeVisible();
    await expectAccessible(page);
    await press(page, 'Back to Home', 'link');
    await expectHeading(page, 'Home');

    // The other tests have practices at the same time, so the server doesn't say this itself.
    await page.route('**/api/staff/practices', (route) =>
      route.fulfill({ json: { practices: [] } }),
    );
    await press(page, 'Practices', 'link');
    await expect(page.getByText('There are no practices yet.')).toBeVisible();
    await expectAccessible(page);
    await press(page, 'Back to Home', 'link');
    await expectHeading(page, 'Home');
    await page.unroute('**/api/staff/practices');
    await press(page, 'Addresses of Old Practices', 'link');
    await expect(page.getByText('All other calls')).toBeVisible();
    await expectHeading(page, 'Addresses of Old Practices');
    await expectAccessible(page);
    await press(page, 'Back to Home', 'link');
    await expectHeading(page, 'Home');
    await changeForAll(page);
    await addPractices(page, colorScheme, abn);
    await inviteAndJoin(page, browser, colorScheme);
    await decideAddresses(browser, page, colorScheme, `chromium ${colorScheme}`);
    await decideEntries(browser, page, colorScheme, `chromium ${colorScheme}`);
    await helpPractices(browser, page, colorScheme, `chromium ${colorScheme}`);
    await stopPractices(browser, page, colorScheme, `chromium ${colorScheme}`);
    await addAnAddress(browser, page, colorScheme, `chromium ${colorScheme}`);
    await findWhatIsStuck(browser, page, colorScheme, `chromium ${colorScheme}`);

    // The end of the time, in two tabs, which nobody touches.
    await second.goto(`${STAFF}/security`);
    await second.getByLabel('Password', { exact: true }).fill(password);
    endSessionsIn(12);
    for (const tab of [page, second]) {
      await expect(tab.getByRole('status')).toContainText('You will be signed out at', {
        timeout: 10_000,
      });
    }
    await expectAccessible(page);
    for (const tab of [page, second]) {
      await expect(tab.getByRole('heading', { level: 1 })).toHaveText('Sign in', {
        timeout: 30_000,
      });
      await expect(tab.getByLabel('Password', { exact: true })).toHaveValue('');
      await expect(tab.getByLabel('6-digit code')).toBeVisible();
    }
    // An earlier set opens nothing.
    await press(page, 'I lost my phone: use a recovery code');
    await fillIn(page, password);
    await fill(page, 'Recovery code', oldCode);
    await page.keyboard.press('Enter');
    await expect(page.getByRole('alert')).toContainText('Each recovery code works only once');
    await expectAccessible(page);

    expectOnlyRefusals(complaints);
  });
}

test('a link that was used shows why it does not work', async ({ page }) => {
  expect(usedLink).not.toBe('');
  await page.goto(usedLink);

  await expect(page.getByRole('status')).toContainText("This link can't be used");
  await expectAccessible(page);
});
