import { expect, type Browser, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newAddressChange, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, open, type Mode } from './screens';
import { secret, STAFF } from './steps';
import { newSent } from './uploads';

/**
 * The Super Admin approves another address for an Old Practice, which also another practice waits for,
 * and then goes back to the earlier one. Chrome does it in sign-in.spec.ts and the others in
 * super-admin.spec.ts, because there is only one Super Admin.
 */
export async function decideAddresses(browser: Browser, page: Page, mode: Mode, label: string) {
  const proposing = newPractice(`Swapping ${label} Clinic`);
  const waiting = newPractice(`Awaiting ${label} Rooms`);
  const staff = newPerson(waiting, `Ondine ${label}`, 'STAFF');
  checkCompletely(proposing, newPerson(proposing, `Cleo ${label}`, 'PRACTICE_ADMIN'));
  checkCompletely(waiting, newPerson(waiting, `Lars ${label}`, 'PRACTICE_ADMIN'));
  const proposer = newPerson(proposing, `Ravi ${label}`, 'STAFF');
  const sent = await newSent(browser, waiting.id, staff, `Traded ${label}`);
  const address = secret(`desk.${label.replaceAll(' ', '.')}@another.example`);
  newAddressChange(proposing, proposer, sent.request, address);
  const place = `${sent.oldPractice} in Dubbo`;
  // The call that confirmed the earlier address has a card too, with the other practice in it.
  const card = page
    .getByRole('listitem')
    .filter({ hasText: sent.oldPractice })
    .filter({ hasText: proposing.name });

  await page.goto(`${STAFF}/old-practice-calls`);
  await expect(card).toContainText(proposing.name);
  await expect(card).toContainText('Requests: 1. Practices: 1.');
  await expect(card).toContainText('The part after the @ is another one.');
  await expectScreen(page, 'Addresses of Old Practices', mode);
  await button(page, `Approve the new address of ${place}`).press('Enter');
  await expect(card.getByText(/^Then .* takes the place of/)).toBeFocused();
  await expectAccessible(page);
  await button(page, `Yes, approve the new address of ${place}`).press('Enter');
  await expect(page.getByText('The new address is approved')).toBeFocused();
  await expect(card).toContainText('Approved. The new address counts');
  await expect(card).toContainText('Requests: 0. Practices: 0.');
  await expectAccessible(page);

  // The practice that waits learns of it, and not from whom.
  const clinic = await open(browser, mode);
  await signInAs(clinic.context, staff);
  await clinic.page.goto(`${STAFF}/requests/${sent.request}`);
  await expect(clinic.page.getByText(/^The email address of this Old Practice was/)).toBeVisible();
  await expect(clinic.page.getByText(address, { exact: true })).toBeVisible();
  for (const unsaid of [proposing.name, proposer.name]) {
    await expect(clinic.page.getByRole('main')).not.toContainText(unsaid);
  }
  await expectScreen(clinic.page, 'Request', mode);
  await clinic.page.goto(sent.link);
  await expectScreen(clinic.page, "This link doesn't work any more", mode);

  await button(page, `Go back to the earlier address of ${place}`).press('Enter');
  await expect(card.getByText(/is the address again/)).toBeFocused();
  await expectAccessible(page);
  await button(page, `Yes, go back to the earlier address of ${place}`).press('Enter');
  await expect(page.getByText('The earlier address counts again.')).toBeFocused();
  await expect(card).toContainText('Approved, and later reversed.');
  await expectAccessible(page);

  // The address is the same as when it was sent, and the link stays dead all the same.
  await clinic.page.goto(sent.link);
  await expectScreen(clinic.page, "This link doesn't work any more", mode);
  expect(clinic.mistakes).toEqual([]);
  await clinic.context.close();
}
