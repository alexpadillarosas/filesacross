import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs, type Person } from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, inDatabase, inEmailTo, secret, STAFF } from './steps';
import { emailLeft, enter, newSent, OPENED } from './uploads';

const ON_HOLD = 'This request is on hold';
const DEAD = "This link doesn't work any more";
const SEND_AGAIN = 'Send the Request again';

/**
 * Staff propose another address for an Old Practice and take it back, then propose it again, and a
 * colleague approves it. Then the Request is sent again, and once more after its email came back and
 * the same address was confirmed again. The Old Practice has its link, and another practice looks on. What the Super
 * Admin does is in changing.ts.
 */
for (const mode of MODES) {
  test(`an address is replaced by two people in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(420_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Replacing ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Tess ${label}`, 'PRACTICE_ADMIN'));
    const proposer = newPerson(practice, `Finn ${label}`, 'STAFF');
    const colleague = newPerson(practice, `Mara ${label}`, 'STAFF');
    const stranger = newPerson(newPractice(`Watching ${label} Rooms`), `Olaf ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, proposer, `Swapped ${label}`);
    inDatabase(
      'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
        ` SELECT '${sent.pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', id, now()` +
        ` FROM core.person WHERE email = '${proposer.email}'`,
    );
    emailLeft(practice.id, sent);
    const address = secret(`reception.${label.replace(' ', '.')}@swapped.example`);
    const place = `${sent.oldPractice} in Dubbo`;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = clinic;
    const status = page.getByRole('status');

    const comeAs = async (context: BrowserContext, person: Person) => {
      await context.clearCookies();
      await signInAs(context, person);
    };
    const choose = async (from: Page) => {
      await from.goto(`${STAFF}/old-practices`);
      await field(from, 'Name, suburb or phone number').fill(sent.oldPractice);
      await button(from, `${sent.oldPractice}, Dubbo, NSW`).first().press('Enter');
      await expectHeading(from, 'Old Practice');
    };
    const fillIn = async () => {
      await button(page, 'The address has changed').press('Enter');
      await expectScreen(page, 'Propose a new address', mode);
      await page.getByRole('checkbox').press('Space');
      await field(page, 'Web page where you found this number').fill('https://listing.example/new');
      await field(page, 'Email address that they gave you').fill(address.toUpperCase());
      await button(page, 'Check before saving').press('Enter');
      await expect(page.getByText(sent.address)).toBeVisible();
      await expect(page.getByText(address)).toBeVisible();
      await expectScreen(page, 'Propose this address?', mode);
    };
    const propose = async () => {
      await button(page, 'Propose this address').press('Enter');
      await expect(status).toHaveText(/^The new address is proposed\./);
    };

    await enter(visitor.page, sent);
    await comeAs(clinic.context, proposer);

    await test.step('Staff see what is missing, and what a proposal does', async () => {
      await choose(page);
      await button(page, 'The address has changed').press('Enter');
      await button(page, 'Check before saving').press('Enter');
      await expect(page.getByRole('checkbox')).toBeFocused();
      await expect(page.getByText('This is not a complete email address.')).toBeVisible();
      await expectAccessible(page);
      await button(page, 'Back to this Old Practice').press('Enter');
      await fillIn();
      await expect(page.getByText(/^All open requests to the old address are/)).toBeVisible();
      await propose();
      await expect(button(page, `Approve the new address of ${place}`)).toHaveCount(0);
      await expectScreen(page, 'Old Practice', mode);
    });

    await test.step('the link is on hold, and the Request says so', async () => {
      await visitor.page.goto(sent.link);
      await expectScreen(visitor.page, ON_HOLD, mode);
      await page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(page.getByText('An address change is proposed.', { exact: true })).toBeVisible();
      // It leads to the Old Practice, and nobody can send it now.
      await expect(
        page.getByText(/^An address change is proposed for this Old Practice/),
      ).toBeVisible();
      await expect(button(page, SEND_AGAIN)).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
    });

    await test.step('another practice sees only that there is one', async () => {
      const other = await open(browser, mode);
      await signInAs(other.context, stranger);
      await choose(other.page);
      await expect(other.page.getByText(/^An address change is proposed\./)).toBeVisible();
      for (const unsaid of [practice.name, proposer.name, address]) {
        await expect(other.page.getByRole('main')).not.toContainText(unsaid);
      }
      await expectAccessible(other.page);
      expect(other.mistakes).toEqual([]);
      await other.context.close();
    });

    await test.step('after it is taken back, the same browser goes on without a code', async () => {
      await choose(page);
      await button(page, `Take back the new address of ${place}`).press('Enter');
      await expect(page.getByText(/^Then .* stays the address\./)).toBeFocused();
      await expectAccessible(page);
      await button(page, `Yes, take back the new address of ${place}`).press('Enter');
      await expect(status).toHaveText(/^The new address is taken back\./);
      await expectScreen(page, 'Old Practice', mode);
      await visitor.page.goto(sent.link);
      await expectHeading(visitor.page, OPENED);
    });

    await test.step('a colleague approves it, and the link is dead', async () => {
      await fillIn();
      await propose();
      await comeAs(clinic.context, colleague);
      await page.goto(`${STAFF}/old-practices`);
      await expect(page.getByText('New addresses that wait for a decision')).toBeVisible();
      await expectScreen(page, 'Old Practices', mode);
      await button(page, `${sent.oldPractice}, Dubbo, NSW`).press('Enter');
      await expect(
        page.getByRole('heading', { name: /^Is this the new address of/ }),
      ).toBeVisible();
      await expectScreen(page, 'Old Practice', mode);
      await button(page, `Approve the new address of ${place}`).press('Enter');
      await expect(page.getByText(/^Then .* takes the place of/)).toBeFocused();
      await expectAccessible(page);
      await button(page, `Yes, approve the new address of ${place}`).press('Enter');
      await expect(status).toHaveText(/^The new address is approved, and counts from now on\./);
      await expect(page.getByText('Email confirmed', { exact: true })).toBeVisible();
      await expectScreen(page, 'Old Practice', mode);
      await visitor.page.goto(sent.link);
      await expectScreen(visitor.page, DEAD, mode);
      await page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(page.getByText('Nothing is sent to the new address by itself.')).toBeVisible();
      await expect(page.getByRole('heading', { name: 'Send this Request again' })).toBeVisible();
      await expect(page.getByText(address, { exact: true })).toBeVisible();
      await expect(page.getByText('Confirmed by phone on')).toBeVisible();
      await expectScreen(page, 'Request', mode);
    });

    let newLink = '';
    await test.step('Staff send it again, also after an undo', async () => {
      await button(page, SEND_AGAIN).press('Enter');
      await button(page, 'Undo').press('Enter');
      await expect(
        page.getByText("Nothing was sent. The old link still doesn't work."),
      ).toBeVisible();
      await expectAccessible(page);
      await button(page, SEND_AGAIN).press('Enter');
      await expect(page.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
      await expect(button(page, SEND_AGAIN)).toHaveCount(0);
      await page.getByText('1 earlier sending').press('Enter');
      await expect(page.getByText(sent.address, { exact: true })).toBeVisible();
      await expectScreen(page, 'Request', mode);
      newLink = await inEmailTo(address, /^(https:\S+\/upload#\S+)$/m);
      secret(newLink.split('#')[1] ?? '');
      await visitor.page.goto(sent.link);
      await expectHeading(visitor.page, DEAD);
      // Only the part after the # is another one, so the page doesn't load again by itself.
      await visitor.page.goto('about:blank');
      await visitor.page.goto(newLink);
      await expectHeading(visitor.page, `${practice.name} is asking for a patient's records`);
    });

    await test.step('its email comes back, and Staff confirm the same address again', async () => {
      inDatabase(
        `SELECT set_config('filesacross.practice', '${practice.id}', true);` +
          ` UPDATE core.email SET report = 'RETURNED' WHERE template = 'REQUEST' AND about_id = '${sent.request}';` +
          ` UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE address = '${address}'`,
      );
      await page.reload();
      await expect(page.getByText(/^The email came back\. No practice can send/)).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await page.getByRole('link', { name: 'Open this Old Practice' }).press('Enter');
      await expect(button(page, 'The address has changed')).toBeVisible();
      await expectScreen(page, 'Old Practice', mode);
      await button(page, 'Confirm this address again').press('Enter');
      await page.getByRole('checkbox').press('Space');
      await field(page, 'Web page where you found this number').fill('https://listing.example/new');
      await field(page, 'Email address that they gave you').fill(address);
      await button(page, 'Check before saving').press('Enter');
      await button(page, 'Confirm this address').press('Enter');
      await expect(status).toHaveText('The address is confirmed.');
      await expectScreen(page, 'Old Practice', mode);
      await visitor.page.goto('about:blank');
      await visitor.page.goto(newLink);
      await expectHeading(visitor.page, DEAD);
      await page.goto(`${STAFF}/requests`);
      await expect(page.getByText('The address is confirmed again. Send again')).toBeVisible();
      await button(page, 'To send again (1)').press('Enter');
      await expect(page.getByRole('listitem')).toHaveCount(1);
      await expectScreen(page, 'All requests', mode);
      await page.getByRole('link', { name: sent.patient }).press('Enter');
      await expect(button(page, SEND_AGAIN)).toBeVisible();
      await expectScreen(page, 'Request', mode);
    });

    expect([...visitor.mistakes, ...clinic.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });
}
