/** The email address is confirmed on the public page, and then the form is signed (Story 7.4). */
import { expect, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { confirmAddress } from './deciding';
import { draw } from './drawing';
import { checkCompletely, newOldPractice, newPerson, newPractice, signInAs } from './people';
import { expectUsableWhenNarrow, newPublicPage, VISITOR } from './publicPages';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, fromDatabase, inEmailTo, secret, STAFF, tabTo } from './steps';
import { test } from './test';

/** Words of no language, so that nothing else in the Directory looks like them. */
const INVENTED = {
  'running light': 'Jaxumplery',
  'running dark': 'Kwibberdon',
  'firefox light': 'Lozzenthrup',
  'firefox dark': 'Mupplewharn',
  'webkit light': 'Nerbiskole',
  'webkit dark': 'Ofquandry',
};
const WHOLE = 'Please check your form';
const ADDRESS = 'Your email address';
const CODE = 'Type the code from the email';
const QUESTION = 'Is this right?';
const SIGNATURE = 'Your signature';
const YES = 'Yes, this is right';
const SIGN = '**/api/visitor/public-pages/*/signature';

const search = (page: Page) => page.getByRole('combobox', { name: 'Name of the old practice' });
const code = (page: Page) => field(page, '6-digit code');

const CLINICS = ['Signing', 'Changing', 'Repeating'] as const;

/** A practice with its page, and one Old Practice that everybody can find. */
function newClinic(label: string, which: (typeof CLINICS)[number]) {
  const place = Object.keys(INVENTED).indexOf(label) + CLINICS.indexOf(which) * 6;
  const practice = newPractice(`${which} ${label} Clinic`);
  const admin = newPerson(practice, `${which} Wattle ${label}`, 'PRACTICE_ADMIN');
  checkCompletely(practice, admin);
  const address = `${which}-${label}`.toLowerCase().replaceAll(' ', '-');
  newPublicPage(practice, address);
  const old = `${INVENTED[label as keyof typeof INVENTED]} ${which} Rooms`;
  const phone = `02555074${String(place).padStart(2, '0')}`;
  const entry = newOldPractice(practice, admin, old, phone);
  confirmAddress(practice, admin, entry, secret(`records.${address}@signing.example`));
  return { practice, old, link: `${VISITOR}/p/${address}` };
}

/** From the first page to the whole form. How that looks is shown in public-form.spec.ts. */
async function fillIn(page: Page, name: string, email: string, old: string) {
  await button(page, 'Start the form').press('Enter');
  await button(page, 'For me').press('Enter');
  await field(page, 'Your full name').fill(name);
  await field(page, 'Your date of birth').fill('23/4/1961');
  await button(page, 'Next').press('Enter');
  await field(page, 'Your email address').fill(email);
  await button(page, 'Next').press('Enter');
  await search(page).fill(old);
  await page.getByRole('option', { name: `${old}, Dubbo, NSW` }).click();
  await button(page, 'Next').press('Enter');
}

/** The email shows it in two halves, and both ways are secret. */
async function codeFor(email: string) {
  const shown = secret(await inEmailTo(email, /^Your code is (\d{3} \d{3})$/m));
  return secret(shown.replace(' ', ''));
}

/** From the whole form to the question whose it is. */
async function confirm(page: Page, email: string) {
  await button(page, 'Next').press('Enter');
  await expectHeading(page, ADDRESS);
  await expect(page.getByText(email, { exact: true })).toBeVisible();
  await button(page, 'Send me a code').press('Enter');
  await expectHeading(page, CODE);
  await code(page).fill(await codeFor(email));
  await code(page).press('Enter');
  await expectHeading(page, QUESTION);
}

/** The server signs it, and the browser never hears that. */
async function loseTheAnswer(page: Page) {
  await page.route(SIGN, async (route) => {
    expect((await route.fetch()).status()).toBe(204);
    await route.abort();
  });
  await button(page, 'Sign').press('Enter');
  await expect(page.getByText(/^We don't know whether it arrived\./)).toBeFocused();
  await page.unroute(SIGN);
}

const packsOf = (practice: string) =>
  fromDatabase(`SELECT count(*) FROM transfers.signing_pack WHERE practice_id = '${practice}'`);

for (const mode of MODES) {
  /** SIGNED, with the keyboard alone, and what Staff find then. */
  test(`somebody confirms the address and signs in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const { practice, old, link: start } = newClinic(label, 'Signing');
    const tail = `${project.name}${mode}`;
    const name = secret(`Invented Sorrel${tail}`);
    const email = secret(`sorrel.${tail}@patient.example`);
    const typed = secret(`Quobble${tail} Surgery`);
    const suburb = secret(`Elsewhereton${tail}`);
    const { context, page, mistakes } = await open(browser, mode);
    page.on('dialog', (dialog) => void dialog.accept());
    await page.goto(start);
    await fillIn(page, name, email, old);
    await expectHeading(page, 'Is someone helping you with this form?');
    await button(page, 'Back').press('Enter');
    await expectHeading(page, 'Your old practice');
    await button(page, 'Add another old practice').press('Enter');
    await search(page).fill(typed);
    await page.getByRole('option', { name: "It isn't in the list" }).click();
    await field(page, 'Its suburb or town').fill(suburb);
    await button(page, 'Add this practice').press('Enter');
    await button(page, 'Next').press('Enter');
    await button(page, 'Next').press('Enter');
    await expectHeading(page, WHOLE);

    await test.step('the address is seen in large text, and gets a code', async () => {
      await tabTo(page, button(page, 'Next'));
      await page.keyboard.press('Enter');
      await expectScreen(page, ADDRESS, mode);
      await expect(page.getByText(email, { exact: true })).toBeVisible();
      await expectUsableWhenNarrow(page);
      await tabTo(page, button(page, 'Send me a code'));
      await page.keyboard.press('Enter');
      await expectScreen(page, CODE, mode);
      await expect(page.getByText(/^If the address is right, a code arrives/)).toBeVisible();
      await expectUsableWhenNarrow(page);
    });

    await test.step('a wrong code opens nothing, and the right one does', async () => {
      const right = await codeFor(email);
      await tabTo(page, code(page));
      await page.keyboard.type(String((Number(right) + 1) % 1_000_000).padStart(6, '0'));
      await page.keyboard.press('Enter');
      await expect(page.getByText("That code isn't right, or it has expired.")).toBeVisible();
      await expect(code(page)).toBeFocused();
      await expect(code(page)).toHaveAttribute('aria-invalid', 'true');
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await page.keyboard.press('ControlOrMeta+a');
      await page.keyboard.type(right);
      await page.keyboard.press('Enter');
      await expectScreen(page, QUESTION, mode);
      await expectUsableWhenNarrow(page);
      expect(packsOf(practice.id)).toBe('0');
    });

    await test.step('the form is signed with the own name', async () => {
      await tabTo(page, button(page, YES));
      await page.keyboard.press('Enter');
      await expectScreen(page, SIGNATURE, mode);
      await expectUsableWhenNarrow(page);
      await tabTo(page, page.getByRole('radio', { name: 'Draw my signature' }));
      await page.keyboard.press('ArrowDown');
      const own = field(page, 'Your full name, as it is on this form');
      await tabTo(page, own);
      await page.keyboard.type('Invented Nobody');
      await tabTo(page, page.getByRole('checkbox'));
      await page.keyboard.press('Space');
      await tabTo(page, button(page, 'Sign'));
      await page.keyboard.press('Enter');
      await expect(page.getByText(/^This isn't the name on the form\./)).toBeFocused();
      await expect(own).toHaveAttribute('aria-invalid', 'true');
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await tabTo(page, own, 'back');
      await page.keyboard.press('ControlOrMeta+a');
      await page.keyboard.type(name);
      await page.keyboard.press('Enter');
      await expectScreen(page, `Thank you. ${practice.name} will check your details.`, mode);
      await expect(
        page.getByText(/^Nothing has been sent to your old practice yet\./),
      ).toBeVisible();
      await expectUsableWhenNarrow(page);
    });

    await test.step('nothing of it is left in the browser', async () => {
      for (const move of [() => page.goBack(), () => page.reload()]) {
        await move();
        for (const one of [name, email, typed]) {
          await expect(page.locator('body')).not.toContainText(one);
        }
      }
    });

    await test.step('one email says the same, without any detail', async () => {
      const all = await inEmailTo(email, /^(Subject: We have your form[\s\S]*)/m);
      // The ID of the practice can have the same digits.
      const text = all.replaceAll(/[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}/g, '');
      expect(text).toContain('Nothing has been sent to your old practice yet.');
      for (const one of [name, '1961', old, typed, suburb]) {
        expect(text).not.toContain(one);
      }
    });

    await test.step('Staff find both Requests, and can send neither', async () => {
      const staff = newPerson(practice, `Signing Myrtle ${label}`, 'STAFF');
      const desk = await open(browser, mode);
      await signInAs(desk.context, staff);
      const { page: own } = desk;
      for (const [where, says] of [
        ['typed_id IS NOT NULL', typed],
        ['entry_id IS NOT NULL', old],
      ] as const) {
        const request = fromDatabase(
          `SELECT id FROM transfers.request WHERE practice_id = '${practice.id}' AND ${where}`,
        );
        await own.goto(`${STAFF}/requests/${request}`);
        await expect(
          own.getByText("This must be checked first. That isn't possible yet."),
        ).toBeVisible();
        await expect(own.getByText('New from website', { exact: true }).first()).toBeVisible();
        await expect(own.getByText(says).first()).toBeVisible();
        await expect(own.getByText(/the practice's public page/).first()).toBeVisible();
        await expect(button(own, 'Send the Request')).toHaveCount(0);
        await expectScreen(own, 'Request', mode);
      }
      await own.goto(`${STAFF}/requests`);
      await expect(own.getByRole('listitem')).toHaveCount(2);
      await expect(link(own, name)).toHaveCount(2);
      await expect(own.getByText(`${typed}, ${suburb}`)).toBeVisible();
      await expectAccessible(own);
      expect(desk.mistakes).toEqual([]);
      await desk.context.close();
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** ADDRESS_CHANGED and LOST: another address needs another code, and two presses are one form. */
  test(`another address needs another code in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const { practice, old, link: start } = newClinic(label, 'Changing');
    const tail = `${project.name}${mode}`;
    const [first, second] = [
      secret(`tansy.first.${tail}@patient.example`),
      secret(`tansy.second.${tail}@patient.example`),
    ];
    const { context, page, mistakes } = await open(browser, mode);
    page.on('dialog', (dialog) => void dialog.accept());
    await page.goto(start);
    await fillIn(page, secret(`Invented Tansy${tail}`), first, old);
    await button(page, 'Next').press('Enter');
    await expectHeading(page, WHOLE);

    await test.step('the code for one address is none for another one', async () => {
      await confirm(page, first);
      await button(page, "No, something isn't right").press('Enter');
      await expectHeading(page, WHOLE);
      await button(page, 'Correct: Contact details').press('Enter');
      await field(page, 'Your email address').fill(second);
      await button(page, 'Save and go to the whole form').press('Enter');
      await expectHeading(page, WHOLE);
      await confirm(page, second);
      await button(page, YES).press('Enter');
      await expectHeading(page, SIGNATURE);
    });

    await test.step('a lost answer is said, and the next press signs nothing twice', async () => {
      await draw(page);
      await expect(page.getByRole('img', { name: 'There is a drawing in the box' })).toBeVisible();
      await loseTheAnswer(page);
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      expect(packsOf(practice.id)).toBe('1');
      await button(page, 'Sign').press('Enter');
      await expectHeading(page, `Thank you. ${practice.name} will check your details.`);
      expect(packsOf(practice.id)).toBe('1');
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** LOST, and then something else is corrected: the form that was signed first counts, and that is said. */
  test(`what is corrected after the signature is not in it in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const { practice, old, link: start } = newClinic(label, 'Repeating');
    const tail = `${project.name}${mode}`;
    const email = secret(`yarrow.${tail}@patient.example`);
    const { context, page, mistakes } = await open(browser, mode);
    page.on('dialog', (dialog) => void dialog.accept());
    await page.goto(start);
    await fillIn(page, secret(`Invented Yarrow${tail}`), email, old);
    await button(page, 'Next').press('Enter');
    await expectHeading(page, WHOLE);
    await confirm(page, email);
    await button(page, YES).press('Enter');
    await expectHeading(page, SIGNATURE);
    await draw(page);
    await loseTheAnswer(page);

    await button(page, 'Go back to the form').press('Enter');
    await expectHeading(page, WHOLE);
    await button(page, 'Correct: Your details').press('Enter');
    await field(page, 'Your full name').fill(secret(`Invented Later${tail}`));
    await button(page, 'Save and go to the whole form').press('Enter');
    await expectHeading(page, WHOLE);
    await button(page, 'Next').press('Enter');
    // The address is confirmed, so nobody is asked for it again.
    await expectHeading(page, QUESTION);
    await button(page, YES).press('Enter');
    await expectHeading(page, SIGNATURE);
    await draw(page);
    await button(page, 'Sign').press('Enter');
    await expectScreen(
      page,
      `${practice.name} already has your form, as you signed it first.`,
      mode,
    );
    await expectUsableWhenNarrow(page);
    expect(packsOf(practice.id)).toBe('1');
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
