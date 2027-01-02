import { expect, type Page } from '@playwright/test';
import { randomInt, randomUUID } from 'node:crypto';
import { expectAccessible } from './apps';
import { newOldPractice, newPerson, newPractice, signInAs, type Person } from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { inDatabase, secret, STAFF } from './steps';
import { test } from './test';

const WARNING = "Don't write medical details. The patient may have a right to ask for these notes.";
const NOTES = /\/requests\/[^/]+\/notes$/;

/** One Request as if somebody had prepared it. Gives its ID. */
function newRequest(practice: string, { email }: Person, entry: string, patient: string): string {
  const [pack, request] = [randomUUID(), randomUUID()];
  const letters = '2345679CDFGHJKMNPQRTVWXY';
  const six = Array.from({ length: 6 }, () => letters[randomInt(letters.length)]).join('');
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth, patient_email,' +
      ' someone_else_signs, form_id, prepared_by, prepared_at)' +
      ` SELECT '${pack}', '${practice}', '${secret(patient)}', '1961-04-23',` +
      ` '${secret(`patient.${pack}@patient.example`)}', false, '${randomUUID()}', id, now()` +
      ` FROM core.person WHERE email = '${email}';` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at) VALUES ('${request}', '${practice}', '${pack}', '${entry}',` +
      ` '${six.slice(0, 3)}-${six.slice(3)}', 'WAITING_FOR_SIGNATURE', now(), now())`,
  );
  return request;
}

/** Nothing is cut off or needs scrolling sideways on a phone, or at a zoom of 200%. */
async function expectUsableOnPhone(page: Page) {
  const size = page.viewportSize();
  for (const width of [640, 375, 320]) {
    await page.setViewportSize({ width, height: 700 });
    const whole = await page.evaluate(() => document.documentElement.scrollWidth);
    expect(whole).toBeLessThanOrEqual(width);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/** ADD, EMPTY_LONG, TWICE, DELETE, DELETE_STAFF and OTHERS. */
for (const mode of MODES) {
  test(`notes are added and deleted in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const place = ['running', 'firefox', 'webkit'].indexOf(project.name) * 2 + MODES.indexOf(mode);
    const { context, page, mistakes } = await open(browser, mode);
    const practice = newPractice(`Notes ${label} Clinic`);
    const staff = newPerson(practice, `Nola ${label}`, 'STAFF');
    const admin = newPerson(practice, `Abel ${label}`, 'PRACTICE_ADMIN');
    const entry = newOldPractice(practice, admin, `Potoroo ${label}`, `025550663${String(place)}`);
    const patient = `Noted ${label}`;
    const request = newRequest(practice.id, staff, entry, patient);
    const address = `${STAFF}/requests/${request}`;
    // Two lines, and what must stay text.
    const first = secret(`Called at ten, ${label}.`);
    const second = secret(`<b>They will look</b> on Friday, ${label}.`);
    const lost = secret(`Its answer was lost, ${label}.`);
    const box = field(page, 'New note');
    const save = button(page, 'Save the note');
    const notes = page.getByRole('listitem').filter({ hasText: staff.name });
    const noteOf = (text: string) => page.getByRole('listitem').filter({ hasText: text });

    await signInAs(context, staff);
    await page.goto(`${STAFF}/requests`);
    await expect(link(page, patient)).toBeVisible();
    await expect(page.getByText('Has notes')).toHaveCount(0);

    await test.step('Staff add a note', async () => {
      await page.goto(address);
      await expect(page.getByRole('heading', { name: 'Notes' })).toBeVisible();
      await expect(page.getByText(WARNING, { exact: true })).toBeVisible();
      await expect(page.getByText('There is no note yet.')).toBeVisible();
      await expectScreen(page, 'Request', mode);
      await save.press('Enter');
      await expect(page.getByText('Write something first. This note is empty.')).toBeVisible();
      await expect(box).toBeFocused();
      await expectAccessible(page);
      await box.fill(`${first}\n${second}`);
      await save.press('Enter');
      await expect(page.getByText('The note is saved.')).toBeVisible();
      await expect(box).toHaveValue('');
      await expect(notes).toHaveCount(1);
      await expect(notes).toContainText(second);
      await expect(page.locator('main b')).toHaveCount(0);
      const [above, below] = await Promise.all(
        // Each line is on a line of its own.
        [first, second].map((line) => notes.getByText(line).evaluate(lineTop, line)),
      );
      expect(below).toBeGreaterThan(above ?? Infinity);
      await expect(button(page, 'Delete this note')).toHaveCount(0);
      await expect(page.getByRole('button', { name: /^Delete the note by / })).toHaveCount(0);
      await expectScreen(page, 'Request', mode);
      await expectUsableOnPhone(page);
    });

    await test.step('A lost answer saves nothing twice', async () => {
      await page.route(NOTES, async (route) => {
        // The server saves it, and the browser never hears of it.
        const answer = await route.fetch();
        expect(answer.status()).toBe(204);
        await route.abort();
      });
      await box.fill(lost);
      await save.press('Enter');
      await expect(page.getByText(/^We can't say whether the note is saved/)).toBeFocused();
      await expect(box).toHaveValue(lost);
      // The list was loaded again, so it says what happened.
      await expect(notes).toHaveCount(2);
      await expectAccessible(page);
      await page.unroute(NOTES);
      await save.press('Enter');
      await expect(page.getByText('The note is saved.')).toBeVisible();
      await expect(box).toHaveValue('');
      await expect(notes).toHaveCount(2);
      // The newest one is first.
      await expect(notes.first()).toContainText(lost);
      await page.reload();
      await expect(notes).toHaveCount(2);
    });

    await test.step('A half-typed note is there again after another page, on a phone', async () => {
      const half = secret(`Half of a note, ${label}`);
      const size = page.viewportSize();
      await page.setViewportSize({ width: 375, height: 700 });
      await box.fill(half);
      await link(page, 'All requests').press('Enter');
      await expect(link(page, patient)).toBeVisible();
      await link(page, patient).press('Enter');
      await expect(box).toHaveValue(half);
      await box.fill('');
      if (size) {
        await page.setViewportSize(size);
      }
    });

    await test.step('The list shows that there are notes, and none of their words', async () => {
      await page.goto(`${STAFF}/requests`);
      await expect(noteOf(patient)).toContainText('Has notes');
      await expect(page.getByRole('main')).not.toContainText(lost);
      await expectScreen(page, 'All requests', mode);
      await expectUsableOnPhone(page);
    });

    await test.step('A Practice Admin deletes one, after a question', async () => {
      await context.clearCookies();
      await signInAs(context, admin);
      await page.goto(address);
      const ask = noteOf(lost).getByRole('button', { name: /^Delete the note by / });
      await ask.press('Enter');
      await expect(page.getByText('Delete this note for good?')).toBeFocused();
      await expectScreen(page, 'Request', mode);
      await expectUsableOnPhone(page);
      await button(page, 'Keep it').press('Enter');
      await expect(ask).toBeFocused();
      await expect(noteOf(lost)).toBeVisible();
      await ask.press('Enter');
      await button(page, 'Delete this note').press('Enter');
      await expect(page.getByText('The note is deleted.')).toBeFocused();
      await expect(page.getByText(lost)).toHaveCount(0);
      await expect(noteOf(first)).toBeVisible();
      await expect(noteOf('A note was deleted.')).toContainText(admin.name);
      await page.reload();
      await expect(noteOf('A note was deleted.')).toBeVisible();
      await expect(page.getByText(lost)).toHaveCount(0);
      await expect(noteOf(first)).toContainText(staff.name);
      await expectScreen(page, 'Request', mode);
    });

    await test.step('Another practice sees nothing', async () => {
      await context.clearCookies();
      const other = newPractice(`Not noted ${label} Clinic`);
      await signInAs(context, newPerson(other, `Oscar ${label}`, 'PRACTICE_ADMIN'));
      await page.goto(address);
      await expect(page.getByText("This Request wasn't found in your practice.")).toBeVisible();
      await expect(page.getByRole('heading', { name: 'Notes' })).toHaveCount(0);
      await expect(page.getByRole('main')).not.toContainText(first);
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** How far down the page this part of a longer text begins. */
function lineTop(element: Element, words: string): number {
  const text = element.firstChild;
  const start = text?.textContent?.indexOf(words) ?? -1;
  if (!text || start < 0) {
    throw new Error('Not in this text');
  }
  const range = document.createRange();
  range.setStart(text, start);
  range.setEnd(text, start + words.length);
  return range.getBoundingClientRect().top;
}
