/** The public page of a practice, where its patients start (Story 7.2). */
import { expect, type Locator, type Page } from '@playwright/test';
import { expectAccessible } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import {
  expectUsableWhenNarrow,
  newPublicPage,
  NONE,
  START,
  takeForGood,
  VISITOR,
} from './publicPages';
import { readQrCode } from './qr';
import { button, expectScreen, field, link, MODES, open } from './screens';
import {
  expectHeading,
  expectOnlyRefusals,
  fromDatabase,
  inDatabase,
  secret,
  STAFF,
  tabTo,
} from './steps';
import { test } from './test';

const ADDRESS = 'Address of the page';
const TAKE = 'Yes, take it and switch on';
/** What is left of an A4 page inside the border of the poster, and its code, in CSS pixels. */
const A4_INSIDE = { width: 680, height: 1009 };
const SIX_CENTIMETRES = 227;
const OPEN = '**/api/visitor/public-pages/open';

/** The real clipboard belongs to whoever uses this computer. */
async function watchClipboard(page: Page) {
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'clipboard', {
      value: {
        writeText: (text: string) => {
          document.documentElement.dataset.copied = text;
          return Promise.resolve();
        },
      },
    });
  });
  return () => page.evaluate(() => document.documentElement.dataset.copied ?? '');
}

/** What the page shows, without what differs each time. */
const shown = (page: Page) => page.locator('main').innerText();

/** How many emails about a practice there ever were, sent or not. */
const emailsOf = (practice: string) =>
  fromDatabase(`SELECT count(*) FROM core.email WHERE practice_id = '${practice}'`);

/** Somebody looks at the page again after something else. */
const look = (page: Page) =>
  page.evaluate(() => {
    window.dispatchEvent(new Event('focus'));
  });

for (const mode of MODES) {
  /** ON, SHOWN, NO_LOGO, TYPED, ADDRESS_WRONG, POSTER and OFF_MEANWHILE. */
  test(`a practice opens and closes its public page in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const address = secret(`paged-${project.name}-${mode}`);
    const practice = newPractice(`Paged ${label} Clinic`);
    const admin = newPerson(practice, `Gale ${label}`, 'PRACTICE_ADMIN');
    checkCompletely(practice, admin);
    const clinic = await open(browser, mode);
    const copied = await watchClipboard(clinic.page);
    await signInAs(clinic.context, admin);
    const emails = emailsOf(practice.id);
    const complaints: string[] = [];
    clinic.page.on('console', (message) => {
      if (message.type() === 'error') {
        complaints.push(message.text());
      }
    });
    /** For a picture of WebKit, Playwright adds a style of its own, which our page refuses. */
    const readCode = async (code: Locator) => {
      const before = [complaints, clinic.mistakes].map((list) => ({ list, length: list.length }));
      const text = await readQrCode(clinic.page, code);
      for (const { list, length } of before) {
        const during = list.splice(length);
        const isOfPicture = (one: string) =>
          project.name === 'webkit' && one.startsWith('Refused to apply a stylesheet');
        expect(during.filter(isOfPicture).length).toBeLessThanOrEqual(1);
        list.push(...during.filter((one) => !isOfPicture(one)));
      }
      return text;
    };
    const optional = clinic.page
      .getByRole('listitem')
      .filter({ hasText: 'Public page (optional)' });

    await test.step('it is off at first, and switched on with an address of its own', async () => {
      await clinic.page.goto(`${STAFF}/practice`);
      await expect(field(clinic.page, ADDRESS)).toHaveValue(
        `paged-${project.name}-${mode}-clinic`.toLowerCase(),
      );
      await expect(optional).toContainText('Optional');
      await expectScreen(clinic.page, 'Practice settings', mode);
      await expectUsableWhenNarrow(clinic.page);
      await field(clinic.page, ADDRESS).fill('log-in');
      await field(clinic.page, ADDRESS).press('Enter');
      await takeForGood(clinic.page, 'log-in', TAKE);
      await expect(field(clinic.page, ADDRESS)).toHaveAttribute('aria-invalid', 'true');
      await expect(
        clinic.page.getByText(/^This address can't be used\. You could take /),
      ).toBeVisible();
      await expectAccessible(clinic.page);
      await field(clinic.page, ADDRESS).fill(address);
      // Enter in the field takes nothing yet.
      await field(clinic.page, ADDRESS).press('Enter');
      await expect(clinic.page.getByText('Take this address for good?')).toBeFocused();
      await expectAccessible(clinic.page);
      await expectUsableWhenNarrow(clinic.page);
      await button(clinic.page, 'No, choose another one').press('Enter');
      await expect(field(clinic.page, ADDRESS)).toBeFocused();
      await expect(optional).toContainText('Optional');
      // With the keyboard alone.
      await tabTo(clinic.page, button(clinic.page, 'Switch on'));
      await clinic.page.keyboard.press('Enter');
      await takeForGood(clinic.page, address, TAKE);
      await expect(clinic.page.getByText('The public page is on.')).toBeFocused();
      await expect(optional).toContainText('On');
      await expectScreen(clinic.page, 'Practice settings', mode);
      await expectUsableWhenNarrow(clinic.page);
    });

    await button(clinic.page, 'Copy the link').press('Enter');
    await expect(clinic.page.getByText('The link is copied.')).toBeVisible();
    const copy = await copied();
    expect(copy).toBe(`${VISITOR}/p/${address}`);

    await test.step('the poster has the code, and fits on one page', async () => {
      await link(clinic.page, 'Print a poster').press('Enter');
      await expectScreen(clinic.page, 'Poster for the public page', mode);
      const poster = clinic.page.getByRole('article', { name: 'The poster' });
      await expect(poster).toContainText(practice.name);
      await expect(poster).toContainText(`${START}${address}`);
      await expect(poster).toContainText('(02) 5550 1999');
      // Light also in dark mode.
      const code = poster.getByRole('img', { name: 'QR code for the public page' });
      expect(await readCode(code)).toBe(copy);
      await expectUsableWhenNarrow(clinic.page);
      await clinic.page.emulateMedia({ media: 'print' });
      await expect(clinic.page.getByRole('heading', { level: 1 })).toBeHidden();
      await expect(button(clinic.page, 'Print the poster')).toBeHidden();
      expect(await readCode(code)).toBe(copy);
      expect((await code.boundingBox())?.width).toBeGreaterThanOrEqual(SIX_CENTIMETRES);
      await clinic.page.emulateMedia({ media: null });
      // Only Chrome can make one without a window.
      if (project.name === 'running') {
        const pdf = (await clinic.page.pdf({ preferCSSPageSize: true })).toString('latin1');
        expect(pdf.match(/\/Type\s*\/Page\b(?!s)/g)).toHaveLength(1);
        const [, width, height] = /\/MediaBox\s*\[\s*0 0 ([\d.]+) ([\d.]+)/.exec(pdf) ?? [];
        expect([Math.round(Number(width)), Math.round(Number(height))]).toEqual([595, 842]);
      }
    });

    const visitor = await open(browser, mode);
    await test.step('whoever has the link sees who it belongs to, and nothing is kept', async () => {
      await visitor.page.goto(copy);
      await expectScreen(visitor.page, practice.name, mode);
      // No search engine keeps it.
      await expect(visitor.page.locator('meta[name="robots"]')).toHaveAttribute(
        'content',
        'noindex',
      );
      await expect(link(visitor.page, 'Phone (02) 5550 1999')).toHaveAttribute(
        'href',
        'tel:0255501999',
      );
      await expect(visitor.page.getByRole('heading', { level: 1 })).toHaveCount(1);
      await expectUsableWhenNarrow(visitor.page);
      await tabTo(visitor.page, link(visitor.page, 'Phone (02) 5550 1999'));
      expect(
        await visitor.page.evaluate(
          () => JSON.stringify([localStorage, sessionStorage]) + document.cookie + document.title,
        ),
      ).toBe('[{},{}]FilesAcross');
      const cookies = await visitor.context.cookies();
      expect(
        cookies.map(({ name, httpOnly, secure, sameSite }) => ({
          ...{ name, httpOnly, secure, sameSite },
        })),
      ).toEqual([
        {
          name: `__Host-page-visit-${fromDatabase(`SELECT id FROM core.public_page WHERE practice_id = '${practice.id}'`)}`,
          ...{ httpOnly: true, secure: true, sameSite: 'Strict' },
        },
      ]);
      // As somebody types it from a poster.
      for (const typed of [`/p/${address.toUpperCase()}/`, `/P/${address.toUpperCase()}`]) {
        await visitor.page.goto(VISITOR + typed);
        await expectHeading(visitor.page, practice.name);
      }
    });

    await test.step('once it is off, it looks like one that never was', async () => {
      await link(clinic.page, 'Back to the practice settings').press('Enter');
      await button(clinic.page, 'Switch off').press('Enter');
      await expect(clinic.page.getByText('Switch off the public page?')).toBeFocused();
      await expectAccessible(clinic.page);
      await button(clinic.page, 'Yes, switch it off').press('Enter');
      await expect(clinic.page.getByText('The public page is off.')).toBeFocused();
      await expect(optional).toContainText('Optional');
      await expectScreen(clinic.page, 'Practice settings', mode);

      await expect(async () => {
        await look(visitor.page);
        await expectHeading(visitor.page, NONE);
      }).toPass({ timeout: 60_000 });
      await expectScreen(visitor.page, NONE, mode);
      await expectUsableWhenNarrow(visitor.page);
      const closed = await shown(visitor.page);
      expect(closed).not.toContain(practice.name);
      expect(closed).not.toMatch(/\d/);
      for (const other of [address, `${address}-never`, 'log-in', 'x', '%20', '']) {
        await visitor.page.goto(`${VISITOR}/p/${other}`);
        await expectHeading(visitor.page, NONE);
        expect(await shown(visitor.page)).toBe(closed);
      }
      await visitor.page.goto(`${VISITOR}/p`);
      await expectHeading(visitor.page, NONE);
    });

    await test.step('on again, the old address works, and the practice sees who did it', async () => {
      await button(clinic.page, 'Switch on').press('Enter');
      await expect(clinic.page.getByText('The public page is on.')).toBeFocused();
      await visitor.page.goto(copy);
      await expectHeading(visitor.page, practice.name);
      await clinic.page.goto(`${STAFF}/practice/history`);
      await expect(clinic.page.getByText('The public page was switched on.')).toHaveCount(2);
      await expect(clinic.page.getByText('The public page was switched off.')).toHaveCount(1);
      // Each of them says which address it was.
      await expect(clinic.page.getByText(`Address: ${address}`)).toHaveCount(3);
      await expectScreen(clinic.page, 'Changes of the practice settings', mode);
    });

    // Nobody of the practice gets an email about it.
    expect(emailsOf(practice.id)).toBe(emails);
    expectOnlyRefusals(complaints);
    expect([...clinic.mistakes, ...visitor.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** POSTER, with the longest name and address, and with the widest letters in the large type. */
  test(`the longest poster fits on one page in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(120_000);
    const label = `${project.name} ${mode}`;
    const names = [
      `Longest ${label} Clinic of the Invented Hills and Valleys `.padEnd(200, 'and Rooms '),
      `WIDEST ${label} `.toUpperCase().padEnd(60, 'WMWMWMW '),
    ].map((name) => name.trimEnd().padEnd(name.length, 'W'));
    for (const [index, name] of names.entries()) {
      const practice = newPractice(name);
      const admin = newPerson(practice, `Poster${String(index)} ${label}`, 'PRACTICE_ADMIN');
      checkCompletely(practice, admin);
      const address = `poster-${String(index)}-${project.name}-${mode}-`.padEnd(60, 'w');
      newPublicPage(practice, address);
      const { context, page, mistakes } = await open(browser, mode);
      await signInAs(context, admin);
      await page.goto(`${STAFF}/practice/poster`);
      const poster = page.getByRole('article', { name: 'The poster' });
      await expect(poster).toContainText(name);
      await expect(poster).toContainText(START + address);
      await page.setViewportSize(A4_INSIDE);
      await page.emulateMedia({ media: 'print' });
      const box = await poster.boundingBox();
      expect(box?.height).toBeLessThanOrEqual(A4_INSIDE.height);
      expect(box?.width).toBeLessThanOrEqual(A4_INSIDE.width);
      if (project.name === 'running') {
        const pdf = (await page.pdf({ preferCSSPageSize: true })).toString('latin1');
        expect(pdf.match(/\/Type\s*\/Page\b(?!s)/g)).toHaveLength(1);
      }
      expect(mistakes).toEqual([]);
      await context.close();
    }
  });

  /** IDLE, TWO_PAGES, and no answer. */
  test(`a visitor has two public pages open in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(180_000);
    const label = `${project.name} ${mode}`;
    const practices = ['First', 'Second'].map((which) => {
      const practice = newPractice(`${which} Visited ${label} Rooms`);
      checkCompletely(practice, newPerson(practice, `${which} Gray ${label}`, 'PRACTICE_ADMIN'));
      const address = `${which.toLowerCase()}-visited-${project.name}-${mode}`;
      newPublicPage(practice, address);
      return { ...practice, link: `${VISITOR}/p/${address}` };
    });
    const [one, two] = practices;
    if (!one || !two) {
      throw new Error('There are two');
    }
    const { context, page, mistakes } = await open(browser, mode);

    await test.step('it says that it is opening, and that nothing answers', async () => {
      await page.route(OPEN, (route) => route.abort('connectionreset'));
      await page.goto(one.link);
      await expect(button(page, 'Try again')).toBeVisible();
      await expectScreen(page, 'Opening the page', mode);
      await expectUsableWhenNarrow(page);
      await page.unroute(OPEN);
      await button(page, 'Try again').press('Enter');
      await expectScreen(page, one.name, mode);
      // The same when the part of the app for it doesn't come.
      const part = '**/assets/PublicPage-*';
      await page.route(part, (route) => route.abort('connectionreset'));
      await page.goto(one.link);
      await expect(button(page, 'Try again')).toBeVisible();
      await expectScreen(page, 'Opening the page', mode);
      await page.unroute(part);
      await button(page, 'Try again').press('Enter');
      await expectHeading(page, one.name);
    });

    const second = await context.newPage();
    await test.step('another window has the page of another practice', async () => {
      await second.goto(two.link);
      await expectHeading(second, two.name);
      await look(page);
      await expectHeading(page, one.name);
      // Each has its own secret.
      expect(await context.cookies()).toHaveLength(2);
      const visits = `SELECT count(*), count(DISTINCT token_hash) FROM core.page_visit WHERE practice_id IN ('${one.id}', '${two.id}')`;
      expect(fromDatabase(visits)).toBe('2|2');
    });

    await test.step('it asks whether somebody is still there, and goes on', async () => {
      // As if nobody had done anything for a long time.
      await page.route(OPEN, async (route) => {
        const answer = await route.fetch();
        const body = (await answer.json()) as object;
        await route.fulfill({
          response: answer,
          json: { ...body, secondsLeft: 115, secondsUntilWarning: 1 },
        });
      });
      await page.goto(one.link);
      await expect(page.getByRole('dialog')).toBeVisible();
      await expect(page.getByRole('dialog')).toContainText('in less than 2 minutes.');
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await expect(button(page, "Yes, I'm still here")).toBeFocused();
      await page.keyboard.press('Enter');
      await expect(page.getByRole('dialog')).toHaveCount(0);
      await expectScreen(page, one.name, mode);
    });

    await test.step('it says when its longest time is nearly over', async () => {
      await page.unroute(OPEN);
      await page.route(OPEN, async (route) => {
        const answer = await route.fetch();
        const body = (await answer.json()) as object;
        await route.fulfill({
          response: answer,
          json: { ...body, secondsLeft: 115, secondsUntilWarning: 1, canStay: false },
        });
      });
      await page.goto(one.link);
      const dialog = page.getByRole('dialog', { name: 'This page will start again soon' });
      await expect(dialog).toContainText('in less than 2 minutes.');
      await expectAccessible(page);
      await expectUsableWhenNarrow(page);
      await expect(button(page, 'Go on')).toBeFocused();
      await page.keyboard.press('Enter');
      await expect(page.getByRole('dialog')).toHaveCount(0);
      await expectScreen(page, one.name, mode);
    });

    await test.step('after its time, whoever comes next opens it again', async () => {
      const ofOne = `practice_id = '${one.id}'`;
      inDatabase(
        `UPDATE core.page_visit SET started_at = now() - interval '2 hours', ends_at = now() - interval '1 hour' WHERE ${ofOne}`,
      );
      await page.unroute(OPEN);
      // At most every few seconds, so once isn't always enough.
      await expect(async () => {
        await look(page);
        expect(
          fromDatabase(`SELECT count(*) FROM core.page_visit WHERE ${ofOne} AND ends_at > now()`),
        ).toBe('1');
      }).toPass({ timeout: 30_000 });
      await expectHeading(page, one.name);
    });
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
