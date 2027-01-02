/** The form that somebody fills in at home, on the public page of a practice (Story 7.3). */
import { expect, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { expectAccessible, setting } from './apps';
import { confirmAddress } from './deciding';
import { checkCompletely, newOldPractice, newPerson, newPractice } from './people';
import { expectUsableWhenNarrow, newPublicPage, VISITOR } from './publicPages';
import { button, expectScreen, field, MODES, open } from './screens';
import { expectHeading, secret, tabTo } from './steps';
import { test } from './test';

/** Words of no language, so that nothing else in the Directory looks like them. */
const INVENTED = {
  'running light': 'Blorvantic',
  'running dark': 'Crundelphy',
  'firefox light': 'Dwizzamore',
  'firefox dark': 'Flumbertov',
  'webkit light': 'Gnarplewix',
  'webkit dark': 'Hyquosteld',
};
const OPEN = '**/api/visitor/public-pages/open';
const STAY = '**/api/visitor/public-pages/*/continue';
const SEARCH = '**/api/visitor/public-pages/*/search';
const SAVE = 'Save and go to the whole form';

const search = (page: Page) => page.getByRole('combobox', { name: 'Name of the old practice' });

/** Everything that the browser could keep of a page. */
async function kept(page: Page) {
  const { stores, ...rest } = await page.evaluate(async () => ({
    stored: JSON.stringify([localStorage, sessionStorage]),
    cookies: document.cookie,
    title: document.title,
    address: window.location.href,
    history: window.history.state as unknown,
    stores: [await caches.keys(), await indexedDB.databases()],
  }));
  // What is in one of these could be anything, so there is none.
  expect(stores).toEqual([[], []]);
  return JSON.stringify([await page.context().cookies(), rest]);
}

/** The server's own answers, with a part of them as the test needs it. */
async function changeAnswers(page: Page, part: object) {
  for (const address of [OPEN, STAY]) {
    await page.route(address, async (route) => {
      const answer = await route.fetch();
      const body = (await answer.json()) as object;
      await route.fulfill({ response: answer, json: answer.ok() ? { ...body, ...part } : body });
    });
  }
}

/** Everything in the database, as text. */
function wholeDatabase() {
  const project = setting('FILESACROSS_COMPOSE_PROJECT');
  const dump = ['pg_dump', '--data-only', '-U', 'postgres', 'filesacross'];
  return execFileSync('docker', ['compose', '-p', project, 'exec', '-T', 'database', ...dump], {
    encoding: 'utf8',
    maxBuffer: 512 * 1024 * 1024,
  });
}

/** A practice with its page, and one Old Practice that everybody can find. */
function newClinic(label: string, which: string) {
  const index = Object.keys(INVENTED).indexOf(label);
  const word = INVENTED[label as keyof typeof INVENTED];
  const practice = newPractice(`${which} ${label} Clinic`);
  const admin = newPerson(practice, `${which} Gum ${label}`, 'PRACTICE_ADMIN');
  checkCompletely(practice, admin);
  const address = `${which}-${label}`.toLowerCase().replaceAll(' ', '-');
  newPublicPage(practice, address);
  const old = `${word} ${which} Rooms`;
  const digits = `${String(['', 'Homely', 'Parental', 'Limited'].indexOf(which))}${String(index)}`;
  const entry = newOldPractice(practice, admin, old, `02555073${digits}`);
  const records = secret(`records.${address}@homeform.example`);
  confirmAddress(practice, admin, entry, records);
  return { practice, old, word, link: `${VISITOR}/p/${address}` };
}

for (const mode of MODES) {
  /** SELF, SEARCH, NOT_LISTED, WRONG, BACK and TWO_TABS, and that nothing is kept. */
  test(`somebody fills in the form for themselves in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const { practice, old, word, link } = newClinic(label, 'Homely');
    const tail = `${project.name}${mode}`;
    const typed = {
      name: secret(`Invented Quillon${tail}`),
      previous: secret(`Invented Formerly${tail}`),
      email: secret(`quillon.${tail}@patient.example`),
      old: secret(`Zorbly${tail} Surgery`),
      suburb: secret(`Nowhereville${tail}`),
      helper: secret(`Invented Helping${tail}`),
    };
    const expectNothingKept = async (page: Page) => {
      // An ID can have the same digits.
      const all = (await kept(page)).replaceAll(/[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}/g, '');
      for (const one of [...Object.values(typed), '1961', word]) {
        expect(all.toLowerCase()).not.toContain(one.toLowerCase());
      }
    };
    const { context, page, mistakes } = await open(browser, mode);
    const questions: string[] = [];
    page.on('dialog', (dialog) => {
      questions.push(dialog.type());
      void dialog.accept();
    });
    await page.goto(link);
    await expectScreen(page, practice.name, mode);
    const atFirst = await page.evaluate(() => window.history.length);

    await test.step('with the keyboard alone, one group of questions at a time', async () => {
      await tabTo(page, button(page, 'Start the form'));
      await page.keyboard.press('Enter');
      await expectScreen(page, 'Who is this for?', mode);
      await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
      await expectUsableWhenNarrow(page);
      await tabTo(page, button(page, 'For me'));
      await page.keyboard.press('Enter');
      await expectHeading(page, 'Your details');
      await tabTo(page, button(page, 'Next'));
      await page.keyboard.press('Enter');
      await expect(field(page, 'Your full name')).toBeFocused();
      await expect(field(page, 'Your full name')).toHaveAttribute('aria-invalid', 'true');
      await expectScreen(page, 'Your details', mode);
      await expectUsableWhenNarrow(page);
      await page.keyboard.type(typed.name);
      await tabTo(page, field(page, 'Your date of birth'));
      await page.keyboard.type('23/4/1961');
      await page.keyboard.press('Tab');
      await page.keyboard.type(typed.previous);
      await page.keyboard.press('Enter');
      await expectScreen(page, 'How can we reach you?', mode);
      await expectUsableWhenNarrow(page);
      await tabTo(page, field(page, 'Your email address'));
      await page.keyboard.type(typed.email);
      await page.keyboard.press('Enter');
      await expectScreen(page, 'Your old practice', mode);
    });

    await test.step('an old practice is found in the list', async () => {
      await tabTo(page, search(page));
      await page.keyboard.type(word.slice(0, 6).toLowerCase());
      const line = page.getByRole('option', { name: `${old}, Dubbo, NSW` });
      await expect(line).toBeVisible();
      await page.keyboard.press('ArrowDown');
      await expect(line).toHaveAttribute('aria-selected', 'true');
      await expectAccessible(page);
      // The list stands in the page, also on a phone and at a zoom of 200%.
      await expectUsableWhenNarrow(page);
      await page.keyboard.press('Enter');
      await expect(page.getByRole('listitem').filter({ hasText: old })).toBeVisible();
      await expect(button(page, 'Add another old practice')).toBeFocused();
      await expectUsableWhenNarrow(page);
    });

    await test.step('another window of the same visit takes nothing away', async () => {
      const second = await context.newPage();
      await second.goto(link);
      await expectHeading(second, practice.name);
      await expect(second.getByText(typed.name)).toHaveCount(0);
      // It has a form of its own.
      await button(second, 'Start the form').press('Enter');
      await button(second, 'For me').press('Enter');
      await expect(field(second, 'Your full name')).toHaveValue('');
      await field(second, 'Your full name').fill('Invented Second');
      await field(second, 'Your date of birth').fill('1/2/1950');
      await button(second, 'Next').press('Enter');
      await expect(field(second, 'Your email address')).toHaveValue('');
      await second.close();
      await expect(page.getByRole('listitem').filter({ hasText: old })).toBeVisible();
    });

    await test.step('and another one is typed', async () => {
      await page.keyboard.press('Enter');
      await expect(search(page)).toBeFocused();
      await page.keyboard.type(typed.old);
      const last = page.getByRole('option', { name: "It isn't in the list" });
      await expect(last).toBeVisible();
      await page.keyboard.press('ArrowUp');
      await page.keyboard.press('Enter');
      const name = field(page, 'Name of the old practice, as you know it');
      await expect(name).toBeFocused();
      await expect(name).toHaveValue(typed.old);
      await tabTo(page, field(page, 'Its suburb or town'));
      await page.keyboard.type(typed.suburb);
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await tabTo(page, button(page, 'Add this practice'));
      await page.keyboard.press('Enter');
      await expect(
        page.getByText(`${typed.old}, ${typed.suburb} (as you wrote it)`, { exact: true }),
      ).toBeVisible();
      await button(page, 'Next').press('Enter');
    });

    await test.step('the whole form says what was typed, and can be corrected', async () => {
      await expectScreen(page, 'Is someone helping you with this form?', mode);
      await page.getByRole('checkbox').press('Space');
      await field(page, 'The full name of the person who helps you').fill(typed.helper);
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await button(page, 'Next').press('Enter');
      await expectScreen(page, 'Please check your form', mode);
      for (const one of [...Object.values(typed), old, '23 April 1961']) {
        await expect(page.getByText(one).first()).toBeVisible();
      }
      await expect(button(page, 'Next')).toBeEnabled();
      await expectUsableWhenNarrow(page);
      await expectNothingKept(page);
      await button(page, 'Correct: Contact details').press('Enter');
      await expectHeading(page, 'How can we reach you?');
      await field(page, 'Your email address').fill('nowhere');
      await button(page, SAVE).press('Enter');
      await expect(page.getByText("This isn't a complete email address.")).toBeVisible();
      await expect(field(page, 'Your email address')).toBeFocused();
      await field(page, 'Your email address').fill(typed.email);
      await button(page, SAVE).press('Enter');
      await expectHeading(page, 'Please check your form');
    });

    await test.step('the browser goes back one step, and nothing is kept there', async () => {
      await page.goBack();
      await expectHeading(page, 'How can we reach you?');
      await expect(field(page, 'Your email address')).toHaveValue(typed.email);
      await button(page, 'Back').press('Enter');
      await expectHeading(page, 'Please check your form');
      expect(await page.evaluate(() => window.history.length)).toBeGreaterThan(atFirst);
      await expectNothingKept(page);
      const all = wholeDatabase();
      // It is the right database.
      expect(all).toContain(practice.name);
      for (const one of Object.values(typed)) {
        expect(all).not.toContain(one);
      }
    });

    await test.step('it is gone once the page is left or loaded again', async () => {
      await page.goto('about:blank');
      // Firefox and Safari don't ask for a page that only the keyboard of a test used.
      if (project.name === 'running') {
        expect(questions).toContain('beforeunload');
      }
      await page.goBack();
      await expectHeading(page, practice.name);
      for (const one of Object.values(typed)) {
        await expect(page.getByText(one)).toHaveCount(0);
      }
      await button(page, 'Start the form').press('Enter');
      await button(page, 'For me').press('Enter');
      await expect(field(page, 'Your full name')).toHaveValue('');
      await expect(field(page, 'Your date of birth')).toHaveValue('');
      await field(page, 'Your full name').fill(typed.name);
      await field(page, 'Your date of birth').fill('23/4/1961');
      await button(page, 'Next').press('Enter');
      await expect(field(page, 'Your email address')).toHaveValue('');
      await field(page, 'Your email address').fill(typed.email);
      await button(page, 'Next').press('Enter');
      await expect(search(page)).toHaveValue('');
      await expect(page.getByRole('listitem')).toHaveCount(0);
      await search(page).fill(word);
      await page.getByRole('option', { name: `${old}, Dubbo, NSW` }).click();
      await button(page, 'Next').press('Enter');
      await expect(page.getByRole('checkbox')).not.toBeChecked();
      await page.getByRole('checkbox').press('Space');
      await expect(field(page, 'The full name of the person who helps you')).toHaveValue('');
      await page.reload();
      await expectHeading(page, practice.name);
      await expectNothingKept(page);
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** OTHER, CHILD, SHARED and IDLE. */
  test(`somebody fills in the form for a child in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const { practice, old, word, link } = newClinic(label, 'Parental');
    const child = secret(`Invented Little${project.name}${mode}`);
    const email = secret(`parent.${project.name}.${mode}@patient.example`);
    const { context, page, mistakes } = await open(browser, mode);
    page.on('dialog', (dialog) => void dialog.accept());
    await page.goto(link);

    const toTheirName = async () => {
      await button(page, 'Start the form').press('Enter');
      await button(page, 'For someone else').press('Enter');
      await expectHeading(page, 'The person the records are about');
    };
    await test.step('it says what is special about a child', async () => {
      await toTheirName();
      await field(page, 'Their full name').fill(child);
      const birth = String(new Date().getFullYear() - 6);
      await field(page, 'Their date of birth').fill(`23/4/${birth}`);
      await expectScreen(page, 'The person the records are about', mode);
      await expectUsableWhenNarrow(page);
      await button(page, 'Next').press('Enter');
      await expectHeading(page, 'How can we reach you both?');
      await button(page, 'Next').press('Enter');
      await expect(field(page, 'Their email address')).toBeFocused();
      await expectScreen(page, 'How can we reach you both?', mode);
      await expectUsableWhenNarrow(page);
      await field(page, 'Their email address').fill(email);
      await field(page, 'Your full name').fill(secret(`Invented Parent${project.name}${mode}`));
      await field(page, 'Your email address').fill(email);
      await page.getByRole('radio', { name: 'A parent' }).press('Space');
      await button(page, 'Next').press('Enter');
      await expectScreen(page, 'Their old practice', mode);
      await search(page).fill(word);
      await page.getByRole('option', { name: `${old}, Dubbo, NSW` }).click();
      await button(page, 'Next').press('Enter');
      await expectScreen(page, 'Please check your form', mode);
      await expect(page.getByText(`${child} is under 18.`).first()).toBeVisible();
      await expectUsableWhenNarrow(page);
    });

    await test.step('"Clear everything" leaves nothing for the next person', async () => {
      await button(page, 'Clear everything').press('Enter');
      const dialog = page.getByRole('dialog', { name: 'Clear everything that you typed?' });
      await expect(dialog).toBeVisible();
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await page.keyboard.press('Escape');
      await expect(dialog).toHaveCount(0);
      await expectHeading(page, 'Please check your form');
      await expect(button(page, 'Clear everything')).toBeFocused();
      await page.keyboard.press('Enter');
      await button(page, 'Yes, clear everything').press('Enter');
      await expectHeading(page, practice.name);
      for (const move of [() => page.goBack(), () => page.goForward()]) {
        await move();
        await expectHeading(page, practice.name);
        await expect(page.getByText(child)).toHaveCount(0);
      }
      await toTheirName();
      await expect(field(page, 'Their full name')).toHaveValue('');
    });

    await test.step('after its time, nothing is there any more', async () => {
      await changeAnswers(page, { secondsLeft: 40, secondsUntilWarning: 15 });
      await page.goto(link);
      await toTheirName();
      const name = field(page, 'Their full name');
      await name.fill(child);
      // Whoever is still there goes on where they were.
      const dialog = page.getByRole('dialog', { name: 'Are you still there?' });
      await expect(dialog).toBeVisible({ timeout: 20_000 });
      await expectAccessible(page);
      await page.keyboard.press('Enter');
      await expect(dialog).toHaveCount(0);
      await expect(name).toBeFocused();
      await expect(name).toHaveValue(child);
      // And then they leave.
      await expect(page.getByRole('heading', { level: 1 })).toHaveText(practice.name, {
        timeout: 60_000,
      });
      await expect(page.getByText(child)).toHaveCount(0);
      await toTheirName();
      await expect(field(page, 'Their full name')).toHaveValue('');
    });
    expect(mistakes).toEqual([]);
    // The page can be asking just now, and a changed answer would come too late.
    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await context.close();
  });

  /** SEARCH_LIMIT and TEN: what the search says when it can't go on. */
  test(`the search for an old practice has its limits in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(120_000);
    const { old, word, link } = newClinic(`${project.name} ${mode}`, 'Limited');
    const { context, page, mistakes } = await open(browser, mode);
    page.on('dialog', (dialog) => void dialog.accept());
    await changeAnswers(page, { mostOldPractices: 1 });
    await page.goto(link);
    await button(page, 'Start the form').press('Enter');
    await button(page, 'For me').press('Enter');
    await field(page, 'Your full name').fill('Invented Limit');
    await field(page, 'Your date of birth').fill('23/4/1961');
    await button(page, 'Next').press('Enter');
    await field(page, 'Your email address').fill('limit@patient.example');
    await button(page, 'Next').press('Enter');
    await expectHeading(page, 'Your old practice');
    const says = async (words: string) => {
      await expect(page.getByText(words)).toBeVisible();
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
    };
    await search(page).fill('a b c');
    await says('Please type a word with at least 3 letters.');
    let code = 'page-search-limit';
    let status = 429;
    await page.route(SEARCH, (route) =>
      route.fulfill({ status, contentType: 'application/problem+json', json: { status, code } }),
    );
    await search(page).fill(word.slice(0, 5));
    await says("You can't search at the moment. Type the name and suburb instead.");
    [status, code] = [500, 'internal-error'];
    await search(page).fill(word.slice(0, 6));
    await says("We couldn't search.");
    await page.unroute(SEARCH);
    await button(page, 'Search again').press('Enter');
    await page.getByRole('option', { name: `${old}, Dubbo, NSW` }).click();
    await says('You can name only 1 old practice on one form.');
    expect(mistakes).toEqual([]);
    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await context.close();
  });
}
