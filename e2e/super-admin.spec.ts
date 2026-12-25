import { expect, test } from '@playwright/test';
import { expectAccessible } from './apps';
import { invite, linkFor, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, secret, STAFF, SUPER_ADMIN } from './steps';

/** Right by their check digits, but of nobody. */
const ABNS = {
  'firefox light': '98 999 999 903',
  'firefox dark': '79 999 999 904',
  'webkit light': '60 999 999 905',
  'webkit dark': '41 999 999 906',
};

/**
 * The screens of the Super Admin in the browsers that aren't Chrome. They run after sign-in.spec.ts,
 * which makes the only Super Admin and ends every session of that account.
 */
for (const mode of MODES) {
  test(`every screen of the Super Admin in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(480_000);
    const label = `${project.name.replace(/ .*/, '')} ${mode}`;
    const { context, page, mistakes } = await open(browser, mode);
    await signInAs(context, { email: SUPER_ADMIN });
    await page.goto(STAFF);
    await expectScreen(page, 'Home', mode);
    await link(page, 'Practices').press('Enter');
    await expect(button(page, 'Add a practice')).toBeVisible();
    await expectScreen(page, 'Practices', mode);

    // One form.
    const name = secret(`Added ${label} Clinic`);
    await button(page, 'Add a practice').press('Enter');
    await expectScreen(page, 'Add a practice', mode);
    await field(page, 'Name of the practice').fill(name);
    await field(page, 'ABN').fill(secret(ABNS[label as keyof typeof ABNS]));
    await field(page, 'ABN').press('Enter');
    await expect(page.getByRole('status')).toHaveText(`${name} was added.`);
    await expectAccessible(page);
    await link(page, `Checks of ${name}`).press('Enter');
    await expect(page.getByText('What you check')).toBeVisible();
    await expectScreen(page, 'Checks of a practice', mode);
    await link(page, 'Back to the practices').press('Enter');
    await link(page, `People of ${name}`).press('Enter');
    await expect(page.getByText('Nobody belongs to this practice yet')).toBeVisible();
    await expectScreen(page, 'People', mode);
    await button(page, 'Invite a Practice Admin').press('Enter');
    await expectScreen(page, 'Invite a Practice Admin', mode);

    // The people of a practice that has some.
    const practice = newPractice(`Led ${label} Clinic`);
    const guest = invite(practice, `Uma ${label}`);
    const admin = newPerson(practice, `Bo ${label}`, 'PRACTICE_ADMIN');
    await page.goto(`${STAFF}/practices`);
    await link(page, `People of ${practice.name}`).press('Enter');
    await button(page, `Send again or cancel: ${guest.name}`).press('Enter');
    await expectScreen(page, 'Change an invitation', mode);
    await button(page, 'Back to the people').press('Enter');
    await button(page, `Reset the sign-in: ${admin.name}`).press('Enter');
    await expectHeading(page, 'Reset the sign-in of a Practice Admin');
    await expectScreen(page, 'Reset the sign-in of a Practice Admin', mode);

    await context.clearCookies();
    await page.goto(linkFor(SUPER_ADMIN, 'set-up'));
    await expect(page.getByRole('img', { name: /^QR code/ })).toBeVisible();
    await expectScreen(page, 'Set up your account', mode);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
