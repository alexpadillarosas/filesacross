import { expect } from '@playwright/test';
import { expectAccessible } from './apps';
import { newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, secret, STAFF } from './steps';
import { test } from './test';

const SEARCH = 'Name, suburb or phone number';
const ADD = "Add a practice that isn't listed";

/**
 * All browsers add to the same list at the same time, and the tests of other files add to it too. The
 * search forgives mistakes, so a name of an animal or a place is found when another test invents one
 * like it. These words are in no language, so that no other name looks like them.
 */
const INVENTED = {
  running: {
    light: { name: 'Vrimquoz Medical', misspelt: 'Vrimquos Medcal', suburb: 'Kiama' },
    dark: { name: 'Yultrebix Rooms', misspelt: 'Yultrebiks Roms', suburb: 'Ballarat' },
  },
  firefox: {
    light: { name: 'Ozgruvim Medical', misspelt: 'Ozgruvin Medcal', suburb: 'Cairns' },
    dark: { name: 'Hjuxandor Clinic', misspelt: 'Hjuksandor Clinc', suburb: 'Broome' },
  },
  webkit: {
    light: { name: 'Quidzermo Medical', misspelt: 'Quitzermo Medcal', suburb: 'Hobart' },
    dark: { name: 'Ekvintash Surgery', misspelt: 'Ekvintasch Surgry', suburb: 'Whyalla' },
  },
};

/** NO_MATCH, ADD_WRONG and ADD in every browser. OTHER_PRACTICE, MISSPELT and SIMILAR in Chrome. */
for (const mode of MODES) {
  test(`an Old Practice is added, and found by another practice in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const { name, misspelt, suburb } = INVENTED[browserName][mode];
    const place = `${name}, ${suburb}, NSW`;
    const digit = Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode);
    const phone = secret(`(02) 5550 31${String(digit)}7`);
    const { context, page, mistakes } = await open(browser, mode);
    const first = newPractice(`First ${label} Clinic`);
    await signInAs(context, newPerson(first, `Uma ${label}`, 'STAFF'));

    await page.goto(STAFF);
    await expectHeading(page, 'Home');
    await link(page, 'Old Practices').press('Enter');
    await expectScreen(page, 'Old Practices', mode);
    await field(page, SEARCH).fill(secret(name));
    await expect(page.getByText('No practice was found.')).toBeVisible();
    await expectAccessible(page);
    await button(page, ADD).press('Enter');
    await expectScreen(page, 'Add an Old Practice', mode);
    await expect(field(page, 'Name of the practice')).toHaveValue(name);

    await field(page, 'Phone number').fill('5550');
    await button(page, 'Check before saving').press('Enter');
    await expect(field(page, 'Suburb or town')).toBeFocused();
    await expect(page.getByText('Choose the state or territory.')).toBeVisible();
    await expect(page.getByText('This is not a complete Australian phone number.')).toBeVisible();
    await expect(page.getByText('It must start with https://.')).toBeVisible();
    await expectAccessible(page);
    await field(page, 'Suburb or town').fill(suburb);
    await page.getByRole('combobox', { name: 'State or territory' }).selectOption('NSW');
    await field(page, 'Phone number').fill(phone);
    await field(page, 'Web page that shows the phone number').fill('https://listing.example/a');
    await button(page, 'Check before saving').press('Enter');
    await expectScreen(page, 'Save this Old Practice?', mode);
    await expect(page.getByText(phone)).toBeVisible();
    await button(page, 'Save it').press('Enter');
    await expect(page.getByRole('status')).toHaveText(`${name} is in the list now.`);
    await expect(page.getByText('Email not confirmed')).toBeVisible();
    await expectScreen(page, 'Old Practice', mode);
    expect(mistakes).toEqual([]);
    if (project.name !== 'running') {
      // Every screen was open. What follows depends on the server, not on the browser.
      await context.close();
      return;
    }
    await context.clearCookies();

    // Somebody of another practice finds it with a mistake, and can't see who added it.
    const second = newPractice(`Second ${label} Clinic`);
    await signInAs(context, newPerson(second, `Vic ${label}`, 'STAFF'));
    await page.goto(`${STAFF}/old-practices`);
    await field(page, SEARCH).fill(secret(misspelt));
    await expect(button(page, place)).toBeVisible();
    await expect(page.getByText(/found\.$/)).toBeVisible();
    await expectAccessible(page);
    expect(page.url()).toBe(`${STAFF}/old-practices`);
    await field(page, SEARCH).focus();
    await page.keyboard.press('Tab');
    await expect(button(page, place)).toBeFocused();
    await button(page, place).press('Enter');
    await expectHeading(page, 'Old Practice');
    await expect(page.getByRole('main')).not.toContainText('First');
    await button(page, 'Back to the search').press('Enter');

    // Adding the same one again shows it first.
    await button(page, ADD).press('Enter');
    await field(page, 'Suburb or town').fill(suburb);
    await page.getByRole('combobox', { name: 'State or territory' }).selectOption('NSW');
    await field(page, 'Phone number').fill(phone);
    await field(page, 'Web page that shows the phone number').fill('https://listing.example/a');
    await button(page, 'Check before saving').press('Enter');
    await expect(page.getByText('Is this the clinic you mean?')).toBeVisible();
    await expectScreen(page, 'Save this Old Practice?', mode);
    await button(page, `Use ${place}`).press('Enter');
    await expectScreen(page, 'Old Practice', mode);

    // Or Staff say themselves that it is another clinic. Then it waits for the Super Admin.
    await button(page, 'Back to the search').press('Enter');
    await button(page, ADD).press('Enter');
    const other = `${name} Annexe`;
    await field(page, 'Name of the practice').fill(other);
    await field(page, 'Suburb or town').fill(suburb);
    await page.getByRole('combobox', { name: 'State or territory' }).selectOption('NSW');
    await field(page, 'Phone number').fill(phone);
    await field(page, 'Web page that shows the phone number').fill('https://listing.example/b');
    await button(page, 'Check before saving').press('Enter');
    await expect(button(page, `Use ${place}`)).toBeVisible();
    await button(page, 'It is none of these: save it').press('Enter');
    await expect(page.getByRole('status')).toHaveText(`${other} is in the list now.`);
    await expect(page.getByText(/^This Old Practice looks like another one/)).toBeVisible();
    await expect(button(page, 'Confirm its email address')).toHaveCount(0);
    await expectScreen(page, 'Old Practice', mode);

    expect(mistakes).toEqual([]);
    await context.close();
  });
}
