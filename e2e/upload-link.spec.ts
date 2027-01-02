/**
 * The Old Practice opens a Request from the link in the email (Story 3.4) or by typing its Reference
 * (Story 3.6), sees it (Story 3.5), and can answer that it doesn't send the records (Story 3.7). Staff
 * can withdraw it at any time until then (Story 3.8).
 */
import { expect, test, type Page } from '@playwright/test';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expectAccessible, setting } from './apps';
import { checkCompletely, newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, MODES, open } from './screens';
import {
  expectHeading,
  expectOnlyRefusals,
  inDatabase,
  inEmailTo,
  secret,
  STAFF,
  tabTo,
} from './steps';
import {
  CODE,
  codeFor,
  emailLeft,
  endTime,
  enter,
  newReference,
  newSent,
  OPENED,
  type,
  TYPING,
  VISITOR,
} from './uploads';

/** The page for a Reference. */
const ASKING = 'Received a request for records?';
const DOWNLOAD = 'Download signed form (PDF)';
const PHONE = '(02) 5550 1999';
/** Where a Request was opened, its address says only which one it is. */
const ADDRESS = /\/upload#open=[\da-f-]{36}$/;

/** As somebody copies it from the email, with spaces, and pastes it with the keyboard or the mouse. */
async function paste(page: Page, text: string) {
  await field(page, CODE).focus();
  // The real clipboard belongs to whoever uses this computer, so the event brings its own.
  const isAllowed = await page.evaluate((pasted) => {
    const clipboardData = new DataTransfer();
    clipboardData.setData('text/plain', pasted);
    const event = new ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true });
    return document.activeElement?.dispatchEvent(event);
  }, text);
  if (isAllowed) {
    await page.keyboard.insertText(text);
  }
}

/** Every browser of these tests has the same address, which all of them may use only 20 times. */
async function typeWrong(page: Page, code: string) {
  inDatabase('DELETE FROM core.network_try');
  await type(page, code);
}

/** So many days from today in Sydney, as somebody types it. */
function inDays(count: number): string {
  const day = new Date(Date.now() + count * 86_400_000);
  return day.toLocaleDateString('en-AU', { timeZone: 'Australia/Sydney' });
}

/** At the width of a phone, which a zoom of 200% also gives, nothing is cut off. */
async function expectAccessibleOnPhone(page: Page) {
  const size = page.viewportSize();
  for (const width of [640, 320]) {
    await page.setViewportSize({ width, height: 700 });
    const [inner, whole] = await page.evaluate(() => [
      window.innerWidth,
      document.documentElement.scrollWidth,
    ]);
    expect(whole).toBeLessThanOrEqual(inner);
    await expectAccessible(page);
  }
  if (size) {
    await page.setViewportSize(size);
  }
}

/** Neither the page, its address nor what the browser keeps for it has any of this. */
async function expectNowhere(page: Page, ...facts: string[]) {
  const all = await page.evaluate(
    () =>
      document.documentElement.outerHTML +
      window.location.href +
      JSON.stringify(localStorage) +
      JSON.stringify(sessionStorage),
  );
  // An ID is made by chance, so any digits can be in it.
  const words = all.replaceAll(/[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}/g, '');
  for (const fact of facts) {
    expect(words).not.toContain(fact);
  }
}

for (const mode of MODES) {
  /** OPEN, RIGHT_CODE, WRONG_CODE, REMEMBER, IDLE and TWO_REQUESTS. */
  test(`two Requests are opened in one browser in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Asking ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Fern ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Lin ${label}`, 'STAFF');
    const one = await newSent(browser, practice.id, staff, `First ${label}`);
    const two = await newSent(browser, practice.id, staff, `Second ${label}`);
    const ask = `${practice.name} is asking for a patient's records`;
    const { context, page, mistakes } = await open(browser, mode);
    const token = one.link.split('#')[1] ?? '';

    await test.step('the link says who asks, and nothing about the patient', async () => {
      await page.goto(one.link);
      await expectScreen(page, ask, mode);
      await expect(page).toHaveURL(ADDRESS);
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      await expectNowhere(page, token, one.patient, one.address, '1961');
      await expectAccessibleOnPhone(page);
    });

    await test.step('a code comes by email, and a wrong one is counted', async () => {
      await button(page, 'Send me a code').press('Enter');
      await expectScreen(page, TYPING, mode);
      await expectAccessibleOnPhone(page);
      const code = await codeFor(one);
      await typeWrong(page, code === '000000' ? '111111' : '000000');
      await expect(page.getByText(/^That code isn't right\..* 4 tries left\.$/)).toBeVisible();
      await expect(field(page, CODE)).toBeFocused();
      await expectScreen(page, TYPING, mode);
    });

    const other = await context.newPage();
    await test.step('another window has another Request, and its code opens only that', async () => {
      await other.goto(two.link);
      await expectHeading(other, ask);
      await button(other, 'Send me a code').press('Enter');
      await expectHeading(other, TYPING);
      await typeWrong(page, await codeFor(two));
      await expect(page.getByText(/3 tries left\.$/)).toBeVisible();
      await page.getByRole('checkbox', { name: 'Remember this computer' }).press('Space');
      await type(page, await codeFor(one));
      await expectScreen(page, `The records of ${one.patient}`, mode);
      await expectHeading(other, TYPING);
      const code = await codeFor(two);
      const pasted = ` ${code.slice(0, 3)} ${code.slice(3)} `;
      await paste(other, pasted);
      await expect(field(other, CODE)).toHaveValue(pasted);
      await field(other, CODE).press('Enter');
      await expectHeading(other, OPENED);
      await expectNowhere(page, token, await codeFor(one), two.patient);
      await expectNowhere(other, one.patient, one.reference);
    });

    await test.step('both stay open when they are loaded again', async () => {
      const addresses = [page.url(), other.url()];
      expect(new Set(addresses).size).toBe(2);
      for (const window of [page, other]) {
        await window.reload();
        await expectHeading(window, OPENED);
      }
      expect([page.url(), other.url()]).toEqual(addresses);
    });

    await test.step('one is closed, and opens again without a code', async () => {
      const leaving = '**/api/visitor/links/*/leave';
      await page.route(leaving, (route) => route.abort('connectionreset'));
      await button(page, 'Close the request').press('Enter');
      await expectScreen(page, 'The request may still be open', mode);
      await page.unroute(leaving);
      await button(page, 'Try again').press('Enter');
      await expectScreen(page, "You've closed the request", mode);
      await expect(page).toHaveURL(`${VISITOR}/upload`);
      await other.reload();
      await expectHeading(other, OPENED);
      await page.goto(one.link);
      await expectHeading(page, OPENED);
    });

    await test.step('one that nobody uses warns, and then closes', async () => {
      const endIn = (seconds: number) => {
        inDatabase(
          `UPDATE core.link_visit SET ends_at = now() + interval '${String(seconds)} seconds'` +
            ` WHERE grant_id = '${two.grant}'`,
        );
      };
      endIn(50);
      await other.reload();
      await expect(other.getByRole('heading', { name: 'Do you need more time?' })).toBeVisible();
      await expectAccessible(other);
      await button(other, 'I need more time').press('Enter');
      await expect(other.getByRole('heading', { name: 'Do you need more time?' })).toHaveCount(0);
      await expectHeading(other, OPENED);
      endIn(4);
      await other.reload();
      await expectScreen(other, 'The request has closed', mode);
      await button(other, 'Open it again').press('Enter');
      await expectScreen(other, 'Please open the link again', mode);
      // The other Request was in use meanwhile.
      await page.reload();
      await expectHeading(page, OPENED);
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** MANY_WRONG, LOCKED, ENDED, SUSPENDED, UNKNOWN and REFERENCE. */
  test(`a link is locked, unlocked and ended in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Locking ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Cy ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Mo ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Third ${label}`);
    const ask = `${practice.name} is asking for a patient's records`;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;

    await test.step('after many wrong codes of others, one more locks the link', async () => {
      await page.goto(sent.link);
      await button(page, 'Send me a code').press('Enter');
      await expectHeading(page, TYPING);
      const code = await codeFor(sent);
      inDatabase(
        'INSERT INTO core.link_try (id, practice_id, grant_id, browser_hash, network_hash, made_at)' +
          ` SELECT gen_random_uuid(), '${practice.id}', '${sent.grant}', sha256(n::text::bytea),` +
          " sha256(('network ' || n)::bytea), now() FROM generate_series(1, 19) n",
      );
      await typeWrong(page, code === '000000' ? '111111' : '000000');
      await expectScreen(page, 'This link is locked', mode);
      await expectAccessibleOnPhone(page);
      await expectNowhere(page, sent.patient);
    });

    await test.step('Staff see it and unlock it', async () => {
      const { page: staffPage } = clinic;
      await signInAs(clinic.context, staff);
      await staffPage.goto(`${STAFF}/requests`);
      await expect(staffPage.getByText('The link is locked', { exact: true })).toBeVisible();
      await expectAccessible(staffPage);
      await staffPage.goto(`${STAFF}/requests/${sent.request}`);
      await expect(staffPage.getByRole('heading', { name: 'The link is locked' })).toBeVisible();
      await expectScreen(staffPage, 'Request', mode);
      await expectAccessibleOnPhone(staffPage);
      await button(staffPage, 'Unlock the link').press('Enter');
      const done = staffPage.getByText(/^The link is unlocked\./);
      await expect(done).toBeFocused();
      await expect(staffPage.getByText('The link was unlocked.', { exact: true })).toBeVisible();
      await expect(staffPage.getByRole('heading', { name: 'The link is locked' })).toHaveCount(0);
      await expectScreen(staffPage, 'Request', mode);
    });

    await test.step('then the same link asks for a new code', async () => {
      await page.goto(sent.link);
      await expectHeading(page, ask);
      await expect(button(page, 'I already have a code')).toHaveCount(0);
    });

    await test.step('it says when it ended, and when the practice is suspended', async () => {
      inDatabase(
        `UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '${sent.request}'`,
      );
      await page.goto(sent.link);
      await expectScreen(page, 'This request has ended', mode);
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      inDatabase(`UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '${practice.id}'`);
      await page.goto(sent.link);
      await expectScreen(page, 'This request is on hold', mode);
      await expectNowhere(page, practice.name, PHONE);
    });

    expect([...visitor.mistakes, ...clinic.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** SEE, SIGNED_FOR, SCRIPTS, PDF, FILE_NAME, CHANGED_FORM, STORE_DOWN, ENDED_MEANWHILE and BACK. */
  test(`the old practice sees the Request in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Seeing ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Vi ${label}`, 'PRACTICE_ADMIN'));
    inDatabase(
      `UPDATE core.practice SET software = 'Invented Records 7' WHERE id = '${practice.id}'`,
    );
    const staff = newPerson(practice, `Jo ${label}`, 'STAFF');
    const patient = 'Zoë محمد عبد الله <Nguyễn>';
    const signer = {
      name: secret('Sam Signer'),
      email: secret('sam@signer.example'),
      authority: 'OTHER',
      words: 'Executor & <friend>',
    } as const;
    const sent = await newSent(browser, practice.id, staff, `Seen ${label}`, {
      ...{ patient, signer, isUrgent: true },
    });
    const title = `The records of ${patient}`;
    const visitor = await open(browser, mode);
    const { page } = visitor;

    await test.step('it shows the patient, who asks and who signed', async () => {
      await enter(page, sent);
      await expectScreen(page, title, mode);
      for (const words of [
        'This request is urgent.',
        '23 April 1961',
        sent.reference,
        `${practice.name} uses Invented Records 7. An XML export is best. A PDF is fine too.`,
        `If you charge a fee, the patient pays it, not ${practice.name}.`,
        `Sam Signer signed the form for ${patient}.`,
        'Contact the patient using the details on your file, not only those on this form.',
        'sam@signer.example',
      ]) {
        await expect(page.getByText(words, { exact: true }).first()).toBeVisible();
      }
      await expect(page.getByText('The drawn signature')).toHaveCount(0);
      await page.getByText('See signed form', { exact: true }).click();
      await expect(
        page.getByRole('heading', { name: `Copy of the signed form for Possum Seen ${label}` }),
      ).toBeVisible();
      await expect(page.getByRole('img', { name: 'The drawn signature' })).toBeVisible();
      await expect(page.getByText('Executor & <friend>', { exact: false }).first()).toBeVisible();
      await expectAccessible(page);
      await expectAccessibleOnPhone(page);
      await expect(page).toHaveTitle('FilesAcross');
      await expect(page).toHaveURL(ADDRESS);
      const kept = await page.evaluate(() =>
        JSON.stringify([localStorage, sessionStorage, window.history.state]),
      );
      expect(kept).not.toMatch(/Zoë|1961|Sam/);
    });

    await test.step('the form is unfolded while the page is printed', async () => {
      const form = page.locator('details');
      await page.getByText('See signed form', { exact: true }).click();
      await expect(form).not.toHaveAttribute('open');
      // A window for printing would wait for a person, so only its two events come.
      await page.evaluate(() => window.dispatchEvent(new Event('beforeprint')));
      await expect(form).toHaveAttribute('open');
      await page.evaluate(() => window.dispatchEvent(new Event('afterprint')));
      await expect(form).not.toHaveAttribute('open');
    });

    await test.step('its form is downloaded by the Reference, and Staff see that', async () => {
      const coming = page.waitForEvent('download');
      await button(page, DOWNLOAD).press('Enter');
      const file = await coming;
      expect(file.suggestedFilename()).toBe(`signed-form-${sent.reference}.pdf`);
      expect(
        readFileSync(await file.path())
          .subarray(0, 5)
          .toString(),
      ).toBe('%PDF-');
      await expect(page.getByText(/^Your browser has the PDF\./)).toBeVisible();
      await expectAccessible(page);
      const clinic = await open(browser, mode);
      await signInAs(clinic.context, staff);
      await clinic.page.goto(`${STAFF}/requests/${sent.request}`);
      await expect(
        clinic.page.getByText('The PDF of the signed form was given to the old practice.'),
      ).toBeVisible();
      expect(clinic.mistakes).toEqual([]);
      await clinic.context.close();
    });

    const asking = '**/api/visitor/links/*/request';
    await test.step('it says so when it could not be asked for', async () => {
      await page.route(asking, (route) => route.abort('connectionreset'));
      await page.reload();
      await expectScreen(page, "We couldn't get the request", mode);
      await page.unroute(asking);
      await page.route(asking, async (route) => {
        const answer = await route.fetch();
        const shown = (await answer.json()) as object;
        await route.fulfill({
          response: answer,
          json: { ...shown, form: null, formState: 'NOT_NOW' },
        });
      });
      await button(page, 'Try again').press('Enter');
      await expectScreen(page, title, mode);
      await expect(page.getByText("We can't show the signed form at the moment.")).toBeVisible();
      await expect(button(page, DOWNLOAD)).toHaveCount(0);
      await page.unroute(asking);
      await button(page, 'Try again').press('Enter');
      await expect(button(page, DOWNLOAD)).toBeVisible();
    });

    const facts = [patient, 'Zoë', '1961', 'Sam Signer', 'sam@signer.example'];
    await test.step('a form that changed shows nothing about the patient', async () => {
      // Backwards, it is another one, and backwards again it is the right one.
      const turnHash = () => {
        inDatabase(
          "UPDATE core.stored_file SET hash = decode(reverse(encode(hash, 'hex')), 'hex')," +
            ` looked_at = looked_at - interval '1 hour' WHERE subject_id = '${sent.pack}'`,
        );
      };
      turnHash();
      await button(page, DOWNLOAD).press('Enter');
      await expectScreen(page, "This request can't be shown", mode);
      await expectNowhere(page, ...facts);
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      await expectAccessibleOnPhone(page);
      turnHash();
      await page.reload();
      await expectHeading(page, title);
    });

    await test.step('nothing comes back with the Back button once it ended', async () => {
      await page.goto(`${VISITOR}/#reference=7KQ-4TX`);
      await expectHeading(page, ASKING);
      await expectNowhere(page, ...facts);
      await page.goto('about:blank');
      inDatabase(
        `UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '${sent.request}'`,
      );
      await page.goBack();
      await expectNowhere(page, ...facts);
      await page.goBack();
      await expectNowhere(page, ...facts);
      await page.goto(sent.link);
      await expectHeading(page, 'This request has ended');
      await expectNowhere(page, ...facts);
    });

    expect(visitor.mistakes).toEqual([]);
    await visitor.context.close();
  });

  /** LONG_NAME, and a PDF whose address is given back while the browser saves it. */
  test(`a very long name is complete on a phone in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Long ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Di ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Ed ${label}`, 'STAFF');
    // As long as a name can be, and without a place where a line could end.
    const patient = `W${'olfeschlegelstein'.repeat(12)}`.slice(0, 199) + 'Z';
    const sent = await newSent(browser, practice.id, staff, `Long ${label}`, { patient });
    const { context, page, mistakes } = await open(browser, mode);
    await enter(page, sent);
    await page.getByText('See signed form', { exact: true }).click();
    await expectAccessibleOnPhone(page);
    await page.setViewportSize({ width: 320, height: 700 });
    const seen = await page.evaluate((name) => {
      const places = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
      const found: { isInside: boolean; isApart: boolean; isDetail: boolean }[] = [];
      while (places.nextNode()) {
        const place = places.currentNode;
        const own = place.parentElement;
        if (!own || !place.textContent?.includes(name)) {
          continue;
        }
        const range = document.createRange();
        range.selectNodeContents(place);
        found.push({
          isInside: [...range.getClientRects()].every(
            ({ left, right }) => left >= 0 && right <= window.innerWidth,
          ),
          isDetail: own.closest('dd') !== null,
          isApart: own.localName === 'bdi' && getComputedStyle(own).unicodeBidi === 'isolate',
        });
      }
      return found;
    }, patient);
    // The title, who signed, the contact details and the form.
    expect(seen.length).toBeGreaterThanOrEqual(4);
    expect(seen.filter(({ isInside }) => !isInside)).toEqual([]);
    expect(seen.filter(({ isDetail }) => isDetail).length).toBeGreaterThanOrEqual(2);
    expect(seen.filter(({ isDetail, isApart }) => isDetail && !isApart)).toEqual([]);

    const coming = page.waitForEvent('download');
    await button(page, DOWNLOAD).press('Enter');
    const file = await coming;
    await button(page, 'Close the request').press('Enter');
    await expectHeading(page, "You've closed the request");
    const pdf = readFileSync(await file.path()).toString('latin1');
    expect(pdf.slice(0, 5)).toBe('%PDF-');
    expect(pdf.trimEnd().slice(-5)).toBe('%%EOF');
    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** SEVERAL: the page itself. The answers and the PDF are in OldPracticeSeesOnlyItselfTest. */
  test(`one of several old practices sees what one alone sees in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Several ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Al ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Dot ${label}`, 'STAFF');
    const patient = 'Several Wanted';
    const seen: string[] = [];
    for (const [number, others] of [
      ['1', []],
      ['2', [`Aardvark ${label}`, `Zebra ${label}`]],
    ] as const) {
      const name = `Several${number} ${label}`;
      const sent = await newSent(browser, practice.id, staff, name, {
        ...{ patient, others: [...others] },
      });
      const { context, page, mistakes } = await open(browser, mode);
      await enter(page, sent);
      await page.getByText('See signed form', { exact: true }).click();
      await expect(page.getByRole('img', { name: 'The drawn signature' })).toBeVisible();
      await expect(button(page, 'Choose files')).toBeVisible();
      await expectNowhere(page, ...others);
      const all = [
        await page.locator('body').ariaSnapshot(),
        await page.evaluate(() => document.body.innerHTML),
      ].join('\n');
      seen.push(
        all
          .replaceAll(sent.reference, 'REFERENCE')
          .replaceAll(`Possum ${name}`, 'OWN NAME')
          // The two were signed at two moments.
          .replaceAll(/\d+:\d\d:\d\d [AP]M/g, 'TIME')
          .replaceAll(/\d{4}-\d\d-\d\dT[\d:.]+Z/g, 'TIME')
          .replaceAll(/\d+ [A-Z][a-z]+ 20\d\d/g, 'DAY'),
      );
      expect(mistakes).toEqual([]);
      await context.close();
    }
    expect(seen[1]).toBe(seen[0]);
  });

  /** REAL, INVENTED, TYPED, NOT_ONE, WRONG_CODE, RIGHT and NO_CODE of Story 3.6. */
  test(`a Request is opened with its Reference in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Typing ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Gus ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Kit ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Typed ${label}`);
    const { context, page, mistakes } = await open(browser, mode);
    const facts = [practice.name, PHONE, sent.patient, sent.address, sent.grant, sent.request];
    const asked: { path: string; body: string }[] = [];
    page.on('request', (request) => {
      asked.push({ path: request.url(), body: request.postData() ?? '' });
    });
    const small = sent.reference.replace('-', ' ').toLowerCase();

    await test.step('the website fills in the box, and nothing is sent', async () => {
      await page.goto(`${VISITOR}/#reference=${encodeURIComponent(small)}`);
      await expectScreen(page, ASKING, mode);
      await expect(page).toHaveURL(`${VISITOR}/`);
      await expect(field(page, 'Reference')).toHaveValue(small);
      await expectAccessibleOnPhone(page);
      expect(asked.filter(({ path }) => path.includes('/references/'))).toEqual([]);
      // Neither the address nor the history has it, and loading the page again empties the box.
      await page.goto('about:blank');
      await page.goBack();
      await expectHeading(page, ASKING);
      expect(await page.evaluate(() => window.location.href)).toBe(`${VISITOR}/`);
      await page.reload();
      await expect(field(page, 'Reference')).toHaveValue('');
    });

    await test.step('what is no Reference is refused without a call', async () => {
      await field(page, 'Reference').fill('0KQ-4TX');
      await field(page, 'Reference').press('Enter');
      await expect(page.getByText(/^This isn't a reference\./)).toBeVisible();
      await expectScreen(page, ASKING, mode);
      await expectAccessibleOnPhone(page);
      expect(asked.filter(({ path }) => path.includes('/references/'))).toEqual([]);
    });

    await test.step('an invented one and a real one look the same', async () => {
      const seen: string[] = [];
      for (const typed of [newReference(), small]) {
        inDatabase('DELETE FROM core.network_try');
        await field(page, 'Reference').fill(typed);
        await button(page, 'Send me a code').press('Enter');
        await expectScreen(page, TYPING, mode);
        const written = typed.replace(' ', '-').toUpperCase();
        await expect(page.getByText(`If ${written} is right`, { exact: false })).toBeVisible();
        await expectAccessibleOnPhone(page);
        await type(page, '000000');
        await expect(page.getByText(/^That code isn't right, .* 4 tries left\.$/)).toBeVisible();
        await expect(field(page, CODE)).toBeFocused();
        await expectScreen(page, TYPING, mode);
        await expectNowhere(page, ...facts);
        seen.push((await page.locator('body').ariaSnapshot()).replaceAll(written, 'REFERENCE'));
        if (typed !== small) {
          await button(page, 'Change the reference').press('Enter');
          await expectHeading(page, ASKING);
        }
      }
      expect(seen[1]).toBe(seen[0]);
    });

    await test.step('the code opens the same page as the link', async () => {
      await page.getByRole('checkbox', { name: 'Remember this computer' }).press('Space');
      await type(page, await codeFor(sent));
      await expectScreen(page, `The records of ${sent.patient}`, mode);
      await expect(page).toHaveURL(ADDRESS);
      await expect(page.getByText(PHONE, { exact: false }).first()).toBeVisible();
      await expect(page.getByText(practice.name, { exact: false }).first()).toBeVisible();
      await expect(button(page, DOWNLOAD)).toBeVisible();
      // The files are asked for after the Request.
      await expect(button(page, 'Choose files')).toBeVisible();
      const byReference = await page.locator('body').ariaSnapshot();
      await page.goto(sent.link);
      await expectHeading(page, OPENED);
      await expect(button(page, DOWNLOAD)).toBeVisible();
      await expect(button(page, 'Choose files')).toBeVisible();
      expect(await page.locator('body').ariaSnapshot()).toBe(byReference);
      await page.reload();
      await expectHeading(page, OPENED);
      await button(page, 'Close the request').press('Enter');
      await expectScreen(page, "You've closed the request", mode);
      await expectAccessibleOnPhone(page);
      await page.getByRole('link', { name: 'Type the reference' }).press('Enter');
      await expectHeading(page, ASKING);
      await expect(page).toHaveURL(`${VISITOR}/`);
      await expect(field(page, 'Reference')).toHaveValue('');
    });

    await test.step('a browser that is remembered needs no other code', async () => {
      await page.goto(VISITOR);
      await field(page, 'Reference').fill(sent.reference);
      await field(page, 'Reference').press('Enter');
      await expectHeading(page, OPENED);
      await expect(page).toHaveURL(ADDRESS);
    });

    const written = [sent.reference, small, encodeURIComponent(small), small.replace(' ', '')];
    expect(
      asked.filter(({ path }) =>
        written.some((one) => path.toUpperCase().includes(one.toUpperCase())),
      ),
    ).toEqual([]);
    expect(asked.some(({ body }) => body.includes(sent.reference))).toBe(true);
    const kept = await page.evaluate(
      () => JSON.stringify(localStorage) + JSON.stringify(sessionStorage) + document.cookie,
    );
    expect(kept).toBe('{}{}');
    expect(mistakes).toEqual([]);
    await context.close();
  });

  /** NOT_OPEN of Story 3.6. */
  test(`a closed and a locked Request look like an invented one in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Silent ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Bea ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Ugo ${label}`, 'STAFF');
    const closed = await newSent(browser, practice.id, staff, `Shut ${label}`);
    const locked = await newSent(browser, practice.id, staff, `Stuck ${label}`);
    const over = await newSent(browser, practice.id, staff, `Late ${label}`);
    endTime(over);
    inDatabase(
      `UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '${closed.request}';` +
        ` UPDATE core.access_grant SET locked_at = now() WHERE id = '${locked.grant}'`,
    );
    const seen: string[] = [];
    for (const reference of [
      newReference(),
      ...[closed, locked, over].map((one) => one.reference),
    ]) {
      inDatabase('DELETE FROM core.network_try');
      const { context, page, mistakes } = await open(browser, mode);
      const all: unknown[] = [];
      const look = async () => {
        all.push(
          await page.locator('body').ariaSnapshot(),
          await page.evaluate(() => document.body.innerHTML),
          (await context.cookies()).map(({ name, domain, path, httpOnly, secure, sameSite }) => [
            ...[name, domain, path, httpOnly, secure, sameSite],
          ]),
        );
      };
      await page.goto(VISITOR);
      await field(page, 'Reference').fill(reference);
      await button(page, 'Send me a code').press('Enter');
      await expectHeading(page, TYPING);
      await look();
      await type(page, '000000');
      await expect(page.getByText(/^That code isn't right, .* 4 tries left\.$/)).toBeVisible();
      await look();
      await button(page, 'Send another code').press('Enter');
      await expect(page.getByText("we've sent another code", { exact: false })).toBeVisible();
      await look();
      await expectNowhere(page, practice.name, PHONE, closed.patient, locked.patient, over.patient);
      seen.push(JSON.stringify(all).replaceAll(reference, 'REFERENCE'));
      expect(mistakes).toEqual([]);
      await context.close();
    }
    expect(seen[1]).toBe(seen[0]);
    expect(seen[2]).toBe(seen[0]);
    expect(seen[3]).toBe(seen[0]);
  });

  /** HELP, REFUSE, REASON, RESUME and RESUME_REFUSED, with an answer that was lost on its way back. */
  test(`the old practice answers, and Staff go on in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Answering ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Eve ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Oli ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Answering ${label}`);
    inDatabase(
      'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
        ` SELECT '${sent.pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', id, now()` +
        ` FROM core.person WHERE email = '${staff.email}'`,
    );
    const inbox = `inbox.${practice.id}@clinic.example`;
    const words = secret(`Invented words of ${label}`);
    const { name } = practice;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;
    let code = '';
    const ofStaff = (title: string) => desk.getByRole('heading', { level: 2, name: title });

    await test.step('they ask for help, and the link still works', async () => {
      code = await enter(page, sent);
      await expect(page.getByText(/^Please don't post a USB stick\./)).toBeVisible();
      await button(page, 'I need help uploading').press('Enter');
      await expectScreen(page, `Ask ${name} for help?`, mode);
      await expectAccessibleOnPhone(page);
      await field(page, 'Is there anything to add?').fill(words);
      await button(page, 'Yes, I need help').press('Enter');
      await expect(page.getByText(`Thank you. ${name} can see your answer.`)).toBeFocused();
      await expectScreen(page, `The records of ${sent.patient}`, mode);
      await page.reload();
      await expect(page.getByText("Your practice's answer: I need help uploading")).toBeVisible();
      await expect(button(page, "I can't send this")).toHaveCount(0);
      await expectNowhere(page, words);
    });

    await test.step('the practice gets an email with the reference only', async () => {
      const email = await inEmailTo(inbox, /^([^]+)$/);
      expect(email).toContain(`\nSubject: There is an answer to request ${sent.reference}\n`);
      for (const about of [sent.patient, words, 'Possum', 'help uploading']) {
        expect(email).not.toContain(about);
      }
    });

    await test.step('Staff read it and let them go on', async () => {
      await signInAs(clinic.context, staff);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await expect(ofStaff('Answer of the Old Practice')).toBeVisible();
      await expect(desk.getByText(words, { exact: true })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await button(desk, 'Resume').press('Enter');
      await expect(desk.getByText(/^The Request is open again\./)).toBeFocused();
      await desk.getByText('1 earlier answer').click();
      await expect(desk.getByText(words, { exact: true })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
    });

    await test.step('each other answer asks first', async () => {
      await page.reload();
      await button(page, "I can't send this").press('Enter');
      await expectScreen(page, "Why can't you send it?", mode);
      await expectAccessibleOnPhone(page);
      await button(page, 'Please phone us first').press('Enter');
      await expectScreen(page, `Ask ${name} to phone you?`, mode);
      await button(page, 'Go back').press('Enter');
      await button(page, "Can't send this").press('Enter');
      await expectScreen(page, `Tell ${name} that you can't send these records?`, mode);
      await button(page, 'Go back').press('Enter');
      await button(page, 'Not a patient here').press('Enter');
      await expectScreen(page, `Tell ${name} that ${sent.patient} isn't your patient?`, mode);
      await expectAccessibleOnPhone(page);
    });

    await test.step('a refusal counts, also when its answer is lost, and ends the link', async () => {
      const answering = '**/api/visitor/links/*/answer';
      await page.route(answering, async (route) => {
        await route.fetch();
        await route.abort('connectionreset');
      });
      await button(page, 'Yes, not a patient here').press('Enter');
      await expectScreen(page, `Thank you. ${name} can see your answer`, mode);
      await page.unroute(answering);
      await expect(page).toHaveURL(`${VISITOR}/upload`);
      await expectNowhere(page, sent.patient, sent.reference);
      await expectAccessibleOnPhone(page);
      await page.goto(sent.link);
      await expectScreen(page, "This link doesn't work any more", mode);
    });

    await test.step('Staff send it again, with another link', async () => {
      await desk.reload();
      await expect(ofStaff('Send this Request again')).toBeVisible();
      await expect(
        desk.getByText("Files that the Old Practice added but hasn't sent yet will be deleted."),
      ).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await button(desk, 'Send the Request again').press('Enter');
      await expect(button(desk, 'Undo')).toBeVisible();
      await expect(desk.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
      const link = await inEmailTo(sent.address, /^(https:\S+\/upload#\S+)$/m);
      secret(link.split('#')[1] ?? '');
      expect(link).not.toBe(sent.link);
      await page.goto(link);
      await expectHeading(page, `${name} is asking for a patient's records`);
      await page.goto(sent.link);
      await expect(page.getByRole('heading', { level: 1 })).not.toContainText('is asking');
    });

    await test.step('after another refusal, another old practice can be asked', async () => {
      const link = await inEmailTo(sent.address, /^(https:\S+\/upload#\S+)$/m);
      secret(link.split('#')[1] ?? '');
      await enter(page, { ...sent, link }, code);
      await button(page, "I can't send this").press('Enter');
      await button(page, "Can't send this").press('Enter');
      await button(page, "Yes, we can't send them").press('Enter');
      await expectHeading(page, `Thank you. ${name} can see your answer`);
      await desk.reload();
      await desk.getByRole('link', { name: 'Ask another Old Practice' }).press('Enter');
      await expectScreen(desk, 'Prepare a Request', mode);
      await expect(field(desk, 'Full name')).toHaveValue(sent.patient);
      await expect(desk.getByText('Possum', { exact: false })).toHaveCount(0);
    });

    expect([...visitor.mistakes, ...clinic.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** CLOSE of Story 3.8. The reason stays with the practice. */
  test(`Staff close a sent Request with a reason in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Closing ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Zita ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Wim ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Closed ${label}`);
    emailLeft(practice.id, sent);
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;
    const why = `Invented reason ${label}`;

    await signInAs(clinic.context, staff);
    await desk.goto(`${STAFF}/requests/${sent.request}`);
    await button(desk, 'Close it for another reason').press('Enter');
    await expect(desk.getByRole('heading', { name: 'Close this Request?' })).toBeFocused();
    await expect(desk.getByText('We tell ', { exact: false })).toBeVisible();
    await button(desk, 'Close this Request').press('Enter');
    await expect(desk.getByText('Choose a reason.')).toBeVisible();
    await desk.getByRole('combobox', { name: 'Reason' }).selectOption('Another reason');
    await field(desk, 'What is the reason?').fill(why);
    await expectScreen(desk, 'Request', mode);
    await expectAccessibleOnPhone(desk);
    await button(desk, 'Close this Request').press('Enter');
    await expect(
      desk.getByText("The Request is closed. Its link doesn't work any more."),
    ).toBeFocused();
    await expect(desk.getByText(why).first()).toBeVisible();
    await expectScreen(desk, 'Request', mode);

    await page.goto(sent.link);
    await expectHeading(page, 'This request has ended');
    await expectNowhere(page, why, sent.patient);
    const subject = `Records request ${sent.reference} from ${practice.name} has ended`;
    const email = await inEmailTo(sent.address, new RegExp(`^([^]*\nSubject: ${subject}\n[^]*)$`));
    expect(email).not.toContain(why);
    expect(email).not.toContain(sent.patient);

    await test.step('the page says what is in the way of opening it again', async () => {
      const inTheWay = async (words: RegExp) => {
        await desk.reload();
        await expect(
          desk.getByRole('heading', { name: "This Request can't be opened again" }),
        ).toBeVisible();
        await expect(desk.getByText(words)).toBeVisible();
        await expect(button(desk, 'Open it again')).toHaveCount(0);
        await expectScreen(desk, 'Request', mode);
      };
      const one = `WHERE id = '${sent.request}'`;
      inDatabase(`UPDATE transfers.request SET send_by = now() - interval '1 minute' ${one}`);
      await inTheWay(/^Its signature is too old\./);
      inDatabase(
        `UPDATE transfers.request SET send_by = now() + interval '90 days' ${one};` +
          ' INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,' +
          ' created_at, practice_id) SELECT gen_random_uuid(), pack_id, entry_id,' +
          " reverse(reference), 'WAITING_FOR_SIGNATURE', now(), now(), practice_id" +
          ` FROM transfers.request ${one}`,
      );
      await inTheWay(/^The same form has another Request to this Old Practice/);
      await expect(desk.getByRole('link', { name: /^Open the Request / })).toBeVisible();
      inDatabase(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN'" +
          ` WHERE pack_id = '${sent.pack}' AND id <> '${sent.request}'`,
      );
    });

    await test.step('they open it again, which brings the old link back to nobody', async () => {
      inDatabase(
        'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
          ` SELECT '${sent.pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', id, now()` +
          ` FROM core.person WHERE email = '${staff.email}'`,
      );
      await desk.reload();
      const title = desk.getByRole('heading', { name: 'Open this Request again' });
      await expect(title).toBeVisible();
      await expect(desk.getByText('Opening it sends nothing.', { exact: false })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await button(desk, 'Open it again').press('Enter');
      await expect(desk.getByText('This Request is open again. Nothing was sent.')).toBeFocused();
      await expect(title).toHaveCount(0);
      await expect(
        desk.getByText('The Request was opened again. Its status is now: Ready to send.'),
      ).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await page.goto('about:blank');
      await page.goto(sent.link);
      await expectHeading(page, "This link doesn't work any more");
    });

    await test.step('once it is sent again, only the new link works', async () => {
      await button(desk, 'Send the Request').press('Enter');
      await expect(desk.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
      const link = await inEmailTo(sent.address, /^(https:\S+\/upload#\S+)$/m);
      secret(link.split('#')[1] ?? '');
      await page.goto('about:blank');
      await page.goto(sent.link);
      await expectHeading(page, "This link doesn't work any more");
      await page.goto(link);
      await expectHeading(page, `${practice.name} is asking for a patient's records`);
    });

    expect(visitor.mistakes).toEqual([]);
    // The reason that was missing first.
    expectOnlyRefusals(clinic.mistakes);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** PAUSE, PAST_THE_LINK, REMIND_ME and BOTH of Story 5.2. */
  test(`reminders are paused, and one is asked for in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Pausing ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Runa ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Tavi ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Paused ${label}`);
    inDatabase(
      'INSERT INTO transfers.patient_check (pack_id, practice_id, state, kind, checked_by, checked_at)' +
        ` SELECT '${sent.pack}', '${practice.id}', 'RECORDED', 'PHOTO_ID_IN_PERSON', id, now()` +
        ` FROM core.person WHERE email = '${staff.email}'`,
    );
    const why = secret(`Invented holidays of ${label}`);
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;

    await test.step('the server makes the link itself, so it can be reminded of', async () => {
      const code = await enter(page, sent);
      await button(page, "I can't send this").press('Enter');
      await button(page, "Can't send this").press('Enter');
      await button(page, "Yes, we can't send them").press('Enter');
      await expectHeading(page, `Thank you. ${practice.name} can see your answer`);
      await signInAs(clinic.context, staff);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await button(desk, 'Send the Request again').press('Enter');
      await expect(desk.getByText('The Request is sent.')).toBeVisible({ timeout: 40_000 });
      const link = await inEmailTo(sent.address, /^(https:\S+\/upload#\S+)$/m);
      secret(link.split('#')[1] ?? '');
      await enter(page, { ...sent, link }, code);
    });

    await test.step('Staff pause them until a day, with a reason', async () => {
      await desk.reload();
      await button(desk, 'Pause reminders').press('Enter');
      await expect(field(desk, 'Pause until')).toBeFocused();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await field(desk, 'Pause until').press('Enter');
      await expect(desk.getByText(/^Enter the day until which the reminders/)).toBeVisible();
      await expect(field(desk, 'Pause until')).toBeFocused();
      await field(desk, 'Reason').fill(why);
      await field(desk, 'Pause until').fill(inDays(20));
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await field(desk, 'Pause until').press('Enter');
      await expect(desk.getByText('The reminders are paused.')).toBeFocused();
      await expect(desk.getByText('The link still works.')).toBeVisible();
      await expect(desk.getByText(why)).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
    });

    await test.step('the old practice chooses a day, and hears nothing about the pause', async () => {
      await page.reload();
      await button(page, 'Remind me on…').press('Enter');
      await expectScreen(page, 'When should we remind you?', mode);
      await expectAccessibleOnPhone(page);
      await field(page, 'Day').fill('31/2/2027');
      await field(page, 'Day').press('Enter');
      await expect(page.getByText(/^This isn't a day in the calendar\./)).toBeVisible();
      await expectScreen(page, 'When should we remind you?', mode);
      await expectAccessibleOnPhone(page);
      await field(page, 'Day').fill(inDays(10));
      await field(page, 'Day').press('Enter');
      await expect(page.getByText('Thank you. The day is saved.')).toBeFocused();
      await expect(page.getByText(/^We'll remind you by email on \w+day /)).toBeVisible();
      await expect(button(page, 'Choose another day')).toBeVisible();
      await expectScreen(page, `The records of ${sent.patient}`, mode);
      await expectAccessibleOnPhone(page);
      await expectNowhere(page, why, 'Paused until');
    });

    await test.step('the list shows both days, and not why', async () => {
      await desk.goto(`${STAFF}/requests`);
      await expect(desk.getByText(/^Paused until \d/)).toBeVisible();
      await expect(desk.getByText(/^Old practice asked for a reminder on \d/)).toBeVisible();
      await expectNowhere(desk, why);
      await expectScreen(desk, 'All requests', mode);
      await expectAccessibleOnPhone(desk);
    });

    await test.step('for a longer pause, Staff extend the link', async () => {
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await expect(desk.getByText(/^Old practice asked for a reminder on \w+day/)).toBeVisible();
      await button(desk, 'Change').press('Enter');
      await field(desk, 'Pause until').fill(inDays(80));
      await field(desk, 'Pause until').press('Enter');
      await expect(desk.getByText(/^The link ends on .* Extend it until /)).toBeFocused();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await button(desk, 'Choose an earlier day').press('Enter');
      await expect(field(desk, 'Pause until')).toBeFocused();
      await expectScreen(desk, 'Request', mode);
      await field(desk, 'Pause until').press('Enter');
      await button(desk, 'Extend and pause').press('Enter');
      await expect(desk.getByText('The pause is changed.')).toBeFocused();
      await expect(desk.getByText(/^The link of the Old Practice was extended\./)).toBeVisible();
      await expectScreen(desk, 'Request', mode);
    });

    await test.step('they end it, and the link works as before', async () => {
      await button(desk, 'End the pause').press('Enter');
      await expect(desk.getByText(/^The pause has ended\./)).toBeFocused();
      await expect(button(desk, 'Pause reminders')).toBeVisible();
      await expect(desk.getByText(why)).toHaveCount(0);
      await expectScreen(desk, 'Request', mode);
      await page.reload();
      await expectHeading(page, OPENED);
    });

    // The days that weren't possible, and the link that was too short.
    expectOnlyRefusals([...visitor.mistakes, ...clinic.mistakes]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** LIST_SOON, EXTEND, LAST_PRESS, LONGEST and ENDED_PAGE of Story 5.3. */
  test(`Staff give a link more time, and it ends in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Longer ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Nia ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Ove ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Longer ${label}`);
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;
    const title = 'How long the link works';
    const extend = desk.getByRole('button', { name: /^Extend until \d/ });
    /** As if it had been sent so many days ago, and worked for so many more. */
    const age = (since: number, left: number) => {
      inDatabase(
        'SET session_replication_role = replica; UPDATE core.access_grant SET' +
          ` made_at = now() - interval '${String(since)} days',` +
          ` expires_at = now() + interval '${String(left)} days' WHERE id = '${sent.grant}'`,
      );
    };
    age(55, 5);

    await test.step('the list shows its day, and its page makes it longer', async () => {
      await signInAs(clinic.context, staff);
      await desk.goto(`${STAFF}/requests`);
      await expect(desk.getByText(/^The link ends on \d/)).toBeVisible();
      await expectScreen(desk, 'All requests', mode);
      await expectAccessibleOnPhone(desk);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await expect(desk.getByRole('heading', { name: title })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      const day = ((await extend.textContent()) ?? '').replace('Extend until ', '');
      await extend.press('Enter');
      await expect(
        desk.getByText(`The link works until ${day} now.`, { exact: false }),
      ).toBeFocused();
      await expect(extend).not.toHaveText(`Extend until ${day}`);
      await expectScreen(desk, 'Request', mode);
      await desk.goto(`${STAFF}/requests`);
      await expect(desk.getByText('Wanted', { exact: false }).first()).toBeVisible();
      await expect(desk.getByText(/^The link ends on/)).toHaveCount(0);
    });

    await test.step('the old practice uses the same link', async () => {
      await enter(page, sent);
      await expectNowhere(page, 'Extend', title);
    });

    await test.step('the last time says so, and then it is as long as it can be', async () => {
      age(145, 20);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await expect(desk.getByText('After that, nobody can extend it again.')).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await extend.press('Enter');
      await expect(desk.getByText(/^This link can't work any longer\./)).toBeVisible();
      await expect(extend).toHaveCount(0);
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
    });

    await test.step('when its time is over, everybody sees that', async () => {
      endTime(sent, 180);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      // The job of every hour can come first, and then it is closed already.
      await expect(
        desk
          .getByText(/^The link's time is over\. This Request closes/)
          .or(desk.getByText('Closed: the link for the Old Practice expired', { exact: true })),
      ).toBeVisible();
      await expect(extend).toHaveCount(0);
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await page.goto(sent.link);
      await expectScreen(page, 'This request has ended', mode);
      await expect(page.getByText('The time to send these records is over.')).toBeVisible();
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      await expectNowhere(page, sent.patient);
      await expectAccessibleOnPhone(page);
    });

    // What the page asked while its time ended.
    expectOnlyRefusals([...visitor.mistakes, ...clinic.mistakes]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** WITHDRAW, PAGE_OPEN and REOPEN of Story 3.8. */
  test(`Staff withdraw a Request that is open in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Ending ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Hugo ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Nell ${label}`, 'STAFF');
    const other = `Wombat ${label}`;
    const sent = await newSent(browser, practice.id, staff, `Ended ${label}`, {
      others: [other],
      days: 14,
    });
    emailLeft(practice.id, sent);
    inDatabase(
      "UPDATE transfers.request SET sent_to = 'invented@old.example', sent_mark = gen_random_uuid() " +
        `WHERE pack_id = '${sent.pack}' AND id <> '${sent.request}';` +
        ` UPDATE transfers.request SET status = 'SENT' WHERE pack_id = '${sent.pack}'` +
        ` AND id <> '${sent.request}'`,
    );
    const possum = `Possum Ended ${label}`;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;
    await enter(page, sent);

    await test.step('Staff see that no reminder can be sent, or that they have run out', async () => {
      await signInAs(clinic.context, staff);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      await expect(desk.getByText('0 of 4', { exact: true })).toBeVisible();
      // The server didn't make this link, so it can't make it again.
      await expect(desk.getByText('No reminder can be sent with this link. Phone')).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      // Now the time of the link is over before the first reminder would be due.
      inDatabase(
        'INSERT INTO core.practice_setting (practice_id, key, value)' +
          ` VALUES ('${practice.id}', 'reminder.interval', 20)`,
      );
      await desk.reload();
      await expect(desk.getByText('No more reminders are sent. Without an answer,')).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      inDatabase(
        `UPDATE transfers.request SET reminders_ran_out_at = now() WHERE id = '${sent.request}'`,
      );
      await desk.reload();
      await expect(desk.getByText('The reminders have run out. Phone the Old')).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
    });

    await test.step('Staff read what it does before anything ends', async () => {
      await button(desk, 'Withdraw it, because the patient changed their mind').press('Enter');
      await expect(desk.getByRole('heading', { name: 'Withdraw this Request?' })).toBeFocused();
      const which = `${sent.patient}, ${possum}, ${sent.reference}`;
      await expect(desk.getByText(which, { exact: true })).toBeVisible();
      await expect(desk.getByText(`We tell ${possum} by email that`)).toBeVisible();
      await expect(desk.getByText('Nothing about the patient is deleted.')).toBeVisible();
      await expect(desk.getByRole('link', { name: `${other}: Sent` })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await expectHeading(page, OPENED);
    });

    await test.step('it ends, and the page says who is told', async () => {
      await button(desk, 'Withdraw this Request').press('Enter');
      await expect(
        desk.getByText("The Request is withdrawn. Its link doesn't work any more."),
      ).toBeFocused();
      await expect(desk.getByText('Closed: the permission was withdrawn').first()).toBeVisible();
      const cannot = desk.getByRole('heading', { name: "This Request can't be opened again" });
      await expect(cannot).toBeVisible();
      await expect(button(desk, 'Open it again')).toHaveCount(0);
      await expect(desk.getByRole('link', { name: 'Prepare a new Request' })).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
    });

    await test.step('the open page ends by itself, and nothing about the patient stays', async () => {
      await expect(page.getByRole('heading', { level: 1 })).toHaveText('This request has ended', {
        timeout: 30_000,
      });
      await expectScreen(page, 'This request has ended', mode);
      await expect(page.getByText("Please don't send anything for it.")).toBeVisible();
      await expect(page.getByText(PHONE, { exact: false })).toBeVisible();
      await expectNowhere(page, sent.patient, sent.reference, '1961', 'withdr');
      await expectAccessibleOnPhone(page);
    });

    await test.step('the link says the same, also in another browser', async () => {
      const another = await open(browser, mode);
      for (const one of [page, another.page]) {
        await one.goto('about:blank');
        await one.goto(sent.link);
        await expectHeading(one, 'This request has ended');
        await expect(one.getByRole('button')).toHaveCount(0);
      }
      expect(another.mistakes).toEqual([]);
      await another.context.close();
    });

    await test.step('the old practice gets an email with the reference only', async () => {
      const subject = `Records request ${sent.reference} from ${practice.name} has ended`;
      const email = await inEmailTo(
        sent.address,
        new RegExp(`^([^]*\nSubject: ${subject}\n[^]*)$`),
      );
      expect(email).toContain("Please don't send anything for it.");
      expect(email).toContain(PHONE);
      for (const about of [sent.patient, 'http', 'withdr', 'patient']) {
        expect(email).not.toContain(about);
      }
      await expect(async () => {
        await desk.reload();
        await expect(desk.getByText(`We have sent ${possum} an email that says`)).toBeVisible({
          timeout: 5000,
        });
      }).toPass({ timeout: 30_000 });
      await expectScreen(desk, 'Request', mode);
    });

    await test.step('the log outside the database has its ID, and nothing about the patient', async () => {
      const folder = join(setting('FILESACROSS_FILES'), 'outside-log');
      const entries = () =>
        readdirSync(folder, { recursive: true, encoding: 'utf8' })
          .filter((name) => /\/\d{12}-[\da-f-]{36}$/.test(name))
          .map((name) => readFileSync(join(folder, name), 'utf8'))
          .filter((line) => line.includes(sent.request));
      await expect.poll(entries, { timeout: 30_000 }).toHaveLength(1);
      expect(entries()[0]).toMatch(
        new RegExp(
          `^1 \\S+ \\d+ \\S+ REQUEST_WITHDRAWN ${practice.id} ${sent.request} - \\S+Z\\n$`,
        ),
      );
    });

    expect([...visitor.mistakes, ...clinic.mistakes]).toEqual([]);
    await visitor.context.close();
    await clinic.context.close();
  });

  /** Story 5.7. How the record arrived stays with the practice. */
  test(`a record arrives another way in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(240_000);
    const label = `${project.name} ${mode}`;
    const practice = newPractice(`Posted ${label} Clinic`);
    checkCompletely(practice, newPerson(practice, `Edda ${label}`, 'PRACTICE_ADMIN'));
    const staff = newPerson(practice, `Ivo ${label}`, 'STAFF');
    const sent = await newSent(browser, practice.id, staff, `Posted ${label}`);
    emailLeft(practice.id, sent);
    const old = `\u2068${sent.oldPractice}\u2069`;
    const visitor = await open(browser, mode);
    const clinic = await open(browser, mode);
    const { page } = visitor;
    const { page: desk } = clinic;
    const title = desk.getByRole('heading', { level: 2, name: 'Arrived another way', exact: true });
    const way = desk.getByRole('combobox', { name: 'How did the record arrive?' });
    await enter(page, sent);

    await test.step('Staff read what it does before anything ends', async () => {
      await signInAs(clinic.context, staff);
      await desk.goto(`${STAFF}/requests/${sent.request}`);
      const first = button(desk, 'Arrived another way');
      await tabTo(desk, first);
      await desk.keyboard.press('Enter');
      await expect(title).toBeFocused();
      await expect(
        desk.getByText(`We email ${old} that nothing more is needed.`, { exact: false }),
      ).toBeVisible();
      await desk.keyboard.press('Escape');
      await button(desk, 'Go back').press('Enter');
      await expect(first).toBeFocused();
      await desk.keyboard.press('Enter');
      await tabTo(desk, button(desk, 'Record it'));
      await desk.keyboard.press('Enter');
      await expect(desk.getByText('Choose how it arrived.')).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await way.selectOption('USB stick');
      await expect(desk.getByText(/^Don't plug it into a practice computer\./)).toBeVisible();
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      await way.selectOption('Paper');
      await expect(desk.getByText(/^Don't plug it into/)).toHaveCount(0);
      await expectHeading(page, OPENED);
    });

    await test.step('it is complete, and the page says who is told', async () => {
      await tabTo(desk, button(desk, 'Record it'));
      await desk.keyboard.press('Enter');
      await expect(title).toBeVisible();
      await expect(desk.getByText('Complete: the record arrived on paper.')).toBeVisible();
      await expect(
        desk.getByText('Arrived another way: Paper. The Request is complete.'),
      ).toBeVisible();
      await expect(way).toHaveCount(0);
      await expectScreen(desk, 'Request', mode);
      await expectAccessibleOnPhone(desk);
      // So nobody presses this twice, and more files can still be asked for.
      await expect(button(desk, 'Arrived another way')).toHaveCount(0);
      await expect(button(desk, 'Ask for more files')).toBeVisible();
    });

    await test.step('the open page and the link end, and say nothing of it', async () => {
      await expect(page.getByRole('heading', { level: 1 })).toHaveText('This request has ended', {
        timeout: 30_000,
      });
      await expectNowhere(page, sent.patient, sent.reference, 'Paper', 'on paper', 'another way');
      await expectAccessibleOnPhone(page);
      await page.goto('about:blank');
      await page.goto(sent.link);
      await expectScreen(page, 'This request has ended', mode);
      await expect(page.getByRole('button')).toHaveCount(0);
      await expectNowhere(page, sent.patient, sent.reference, 'Paper', 'on paper', 'another way');
    });

    await test.step('the old practice gets one email with the reference only', async () => {
      const email = await inEmailTo(
        sent.address,
        new RegExp(`^([^]*\nSubject: [^\n]*${sent.reference}[^\n]*\n[^]*nothing[^]*)$`),
      );
      for (const about of [sent.patient, 'http', 'aper', 'another way', staff.name]) {
        expect(email).not.toContain(about);
      }
      await expect(async () => {
        await desk.reload();
        await expect(
          desk.getByText(`We have sent ${old} an email that nothing more is needed.`),
        ).toBeVisible({ timeout: 5000 });
      }).toPass({ timeout: 30_000 });
      await expectScreen(desk, 'Request', mode);
    });

    expectOnlyRefusals([...visitor.mistakes, ...clinic.mistakes]);
    await visitor.context.close();
    await clinic.context.close();
  });

  test(`a link that can't be opened says so in ${mode}`, async ({ browser }) => {
    const { context, page, mistakes } = await open(browser, mode);
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expectScreen(page, "This link doesn't work", mode);
    await expect(page).toHaveURL(`${VISITOR}/upload`);
    await page.route('**/api/visitor/links**', (route) => route.abort('connectionreset'));
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expect(button(page, 'Try again')).toBeVisible();
    await expectScreen(page, 'Opening the request', mode);
    await page.unroute('**/api/visitor/links**');
    await button(page, 'Try again').press('Enter');
    await expectHeading(page, "This link doesn't work");

    await page.addInitScript(() => {
      Object.defineProperty(Navigator.prototype, 'cookieEnabled', { get: () => false });
    });
    await page.goto(`${VISITOR}/`);
    await page.goto(`${VISITOR}/upload#invented-link`);
    await expectScreen(page, 'This browser blocks cookies', mode);
    expect(mistakes).toEqual([]);
    await context.close();
  });
}
