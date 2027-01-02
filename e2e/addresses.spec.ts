import { expect } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newOldPractice, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, secret, STAFF } from './steps';
import { test } from './test';

const SEARCH = 'Name, suburb or phone number';
const PAGE = 'Web page where you found this number';
const GIVEN = 'Email address that they gave you';

/**
 * All browsers use the same Directory at the same time, so each has names of its own. They look like
 * none that directory.spec.ts searches for.
 */
const INVENTED = {
  running: { light: 'Fjord', dark: 'Zephyr' },
  firefox: { light: 'Gypsum', dark: 'Obelisk' },
  webkit: { light: 'Xylem', dark: 'Yucca' },
};

/** MISSING, OWN_NUMBER and SECOND_PERSON in every browser. CONFIRM and OTHER_PRACTICE in Chrome. */
for (const mode of MODES) {
  test(`an address is confirmed by a call in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const browserName = project.name as keyof typeof INVENTED;
    const invented = INVENTED[browserName][mode];
    const digit = Object.keys(INVENTED).indexOf(browserName) * 2 + MODES.indexOf(mode);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Calling ${label} Clinic`);
    const adder = newPerson(practice, `Fay ${label}`, 'PRACTICE_ADMIN');
    const colleague = newPerson(practice, `Gil ${label}`, 'STAFF');
    checkCompletely(practice, adder);
    const own = secret(`${invented} East`);
    newOldPractice(practice, adder, own, `025550661${String(digit)}`);
    const address = secret(`records@${invented.toLowerCase()}.example`);
    const choose = async (name: string) => {
      await page.goto(`${STAFF}/old-practices`);
      await field(page, SEARCH).fill(name);
      await button(page, `${name}, Dubbo, NSW`).press('Enter');
      await expectHeading(page, 'Old Practice');
    };

    // Whoever added the number calls it.
    await signInAs(context, adder);
    await choose(own);
    await button(page, 'Confirm its email address').press('Enter');
    await expectScreen(page, 'Confirm an email address', mode);
    await button(page, 'Check before saving').press('Enter');
    await expect(page.getByRole('checkbox')).toBeFocused();
    await expect(page.getByText('Call the number first')).toBeVisible();
    await expect(page.getByText('This is not the complete address of a web page.')).toBeVisible();
    await expect(page.getByText('This is not a complete email address.')).toBeVisible();
    await expectAccessible(page);
    await page.keyboard.press('Space');
    await field(page, PAGE).fill('https://listing.example/called');
    await field(page, GIVEN).fill(secret(address.toUpperCase()));
    await button(page, 'Check before saving').press('Enter');
    await expect(page.getByText(address)).toBeVisible();
    await expectScreen(page, 'Save this address?', mode);
    await button(page, 'Save it for a second person').press('Enter');
    await expect(page.getByRole('status')).toHaveText(
      'The address is saved. It waits for a second person.',
    );
    await expect(page.getByText('Email not confirmed')).toBeVisible();
    await expect(page.getByRole('button', { name: /^Yes/ })).toHaveCount(0);
    await expectScreen(page, 'Old Practice', mode);

    // Somebody else of the practice finds it under the search.
    await context.clearCookies();
    await signInAs(context, colleague);
    await page.goto(`${STAFF}/old-practices`);
    await expect(page.getByText('Waiting for a second person')).toBeVisible();
    await expectScreen(page, 'Old Practices', mode);
    await button(page, `${own}, Dubbo, NSW`).press('Enter');
    await expect(page.getByRole('heading', { name: `belong to ${own} in Dubbo?` })).toBeVisible();
    await expectScreen(page, 'Old Practice', mode);
    await page.getByRole('button', { name: /^Yes, such a page shows/ }).press('Enter');
    await expect(page.getByText("You can't undo this.")).toBeFocused();
    await expectAccessible(page);
    await button(page, `Yes, confirm the address of ${own} in Dubbo`).press('Enter');
    await expect(page.getByRole('status')).toHaveText('The address is confirmed.');
    await expect(page.getByText('Email confirmed', { exact: true })).toBeVisible();
    await expectScreen(page, 'Old Practice', mode);
    expect(mistakes).toEqual([]);
    if (project.name !== 'running') {
      // Every screen was open. What follows depends on the server, not on the browser.
      await context.close();
      return;
    }

    // The number of somebody else needs no second person.
    const other = newPractice(`Second ${label} Clinic`);
    const stranger = newPerson(other, `Hal ${label}`, 'STAFF');
    const theirs = secret(`${invented} West`);
    newOldPractice(other, stranger, theirs, `025550662${String(digit)}`);
    await choose(theirs);
    await button(page, 'Confirm its email address').press('Enter');
    await page.getByRole('checkbox').press('Space');
    await field(page, PAGE).fill('https://listing.example/called');
    await field(page, GIVEN).fill(address);
    await button(page, 'Check before saving').press('Enter');
    await button(page, 'Confirm this address').press('Enter');
    await expect(page.getByRole('status')).toHaveText('The address is confirmed.');

    // The other practice, which isn't checked, sees only that it is confirmed.
    await context.clearCookies();
    await signInAs(context, stranger);
    for (const name of [own, theirs]) {
      await choose(name);
      await expect(page.getByText('Email confirmed', { exact: true })).toBeVisible();
      await expect(page.getByText(address)).toBeVisible();
      const main = page.getByRole('main');
      for (const secretOfThem of [
        'Calling',
        adder.name,
        colleague.name,
        'listing.example/called',
      ]) {
        await expect(main).not.toContainText(secretOfThem);
      }
      await expect(button(page, 'Confirm its email address')).toHaveCount(0);
    }
    await expectAccessible(page);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
