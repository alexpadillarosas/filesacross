/**
 * Staff show a code, and the practice's tablet opens the form with it (Story 2.4). The Patient signs
 * there (Story 2.9), on the own phone (Story 2.6), or at home from the link in an email (Story 7.1).
 */
import {
  devices,
  expect,
  test,
  type Browser,
  type BrowserContext,
  type BrowserContextOptions,
  type Locator,
  type Page,
} from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { expectAccessible, expectNoViolations, PROBLEM, setting } from './apps';
import { newPerson, newPractice, signInAs } from './people';
import { button, expectScreen, field, link, MODES, open, type Mode } from './screens';
import { expectHeading, fromDatabase, inDatabase, inEmailTo, secret, STAFF, tabTo } from './steps';

const TABLET = setting('FILESACROSS_VISITOR_ORIGIN');
/** What anybody finds at that address, whether a form was open or not. */
const NEUTRAL = 'Received a request for records?';
const BIRTH = 'First, the date of birth';
const FORM = 'Please read this form';
const SIGNATURE = 'Your signature';
const THANKS = 'Thank you. Please return the tablet.';
const RIGHT = '23/4/1961';
const PRACTICE_PHONE = '0255509876';

/** As when all three checks were recorded (Story 1.7). */
function check(practice: { id: string; name: string }) {
  const identity = randomUUID();
  const one = (kind: string, columns: string, values: string) =>
    ` INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at, practice_id, ${columns})` +
    ` VALUES ('${identity}', '${kind}', gen_random_uuid(), now(), '${practice.id}', ${values});`;
  inDatabase(
    'INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)' +
      ` VALUES ('${identity}', 1, '${practice.name}', '92999999908', '${secret(PRACTICE_PHONE)}',` +
      ` 'inbox@clinic.example', '${practice.id}');` +
      one('ABN', 'register_name', "'Invented Register Name'") +
      one('LISTING', 'listing', "'https://listing.example/invented'") +
      one(
        'CALL',
        'practice_admin_id, admin_name, admin_email',
        `(SELECT id FROM core.person WHERE practice_id = '${practice.id}' LIMIT 1),` +
          " 'Invented Person', 'checked@clinic.example'",
      ),
  );
}

interface Pack {
  id: string;
  /** The first of its Requests. */
  request: string;
  /** The second one. */
  other: string;
  oldPractices: string[];
}

function newPack(practice: string, email: string, patient: string, label: string): Pack {
  const [id, request, other] = [randomUUID(), randomUUID(), randomUUID()];
  // Unlike the names in directory.spec.ts, whose search also finds what is only similar.
  const oldPractices = [`Platypus ${label}`, `Lorikeet ${label}`];
  inDatabase(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, previous_name,' +
      ' date_of_birth, patient_email, patient_phone, someone_else_signs, form_id, prepared_by,' +
      ` prepared_at, appointment_date) SELECT '${id}', '${practice}', '${secret(patient)}',` +
      ` '${secret(`Before ${patient}`)}', '1961-04-23', '${secret(`p.${id}@patient.example`)}',` +
      ` '0491570006', false, gen_random_uuid(), id, now(), '2027-02-03'` +
      ` FROM core.person WHERE email = '${email}';` +
      oldPractices
        .map((name, place) => {
          const entry = randomUUID();
          return (
            ' INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,' +
            ` needs_approval) VALUES ('${entry}', '${name}', 'Dubbo', 'NSW',` +
            ` '02555${String(Math.random()).slice(2, 7)}', 'https://listing.example/f', false);` +
            ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
            ` status_since, created_at) VALUES ('${place ? other : request}', '${practice}',` +
            ` '${id}', '${entry}', '${newReference()}', 'WAITING_FOR_SIGNATURE', now(), now());`
          );
        })
        .join(''),
  );
  return { id, request, other, oldPractices };
}

const LETTERS = '29CDFGHJKMNPQRTVWXY';
const newReference = () => {
  const letters = Array.from(
    { length: 6 },
    () => LETTERS[Math.floor(Math.random() * LETTERS.length)] ?? '9',
  ).join('');
  return `${letters.slice(0, 3)}-${letters.slice(3)}`;
};

/** Staff press the button, and the test reads the answer that becomes the QR code. */
async function showCode(staff: Page, name: string): Promise<string> {
  const answered = staff.waitForResponse((answer) => answer.url().endsWith('/form/code'));
  await button(staff, name).press('Enter');
  const { address } = (await (await answered).json()) as { address: string };
  expect(address).toMatch(new RegExp(`^${TABLET}/#form=[\\w-]{43}$`));
  secret(address.split('=')[1] ?? '');
  await expect(staff.getByRole('img', { name: /^QR code/ })).toBeVisible();
  return address;
}

const birth = (page: Page) => page.getByRole('textbox', { name: 'Date of birth' });

async function give(page: Page, date: string) {
  await birth(page).fill(secret(date));
  await birth(page).press('Enter');
}

/** The server changes the end of the time, because nobody waits for five minutes here. */
const endIn = (pack: Pack, seconds: number) => {
  inDatabase(
    `UPDATE core.visitor_session SET ends_at = now() + interval '${String(seconds)} seconds'` +
      ` WHERE grant_id IN (SELECT id FROM core.access_grant WHERE subject_id = '${pack.id}')`,
  );
};

/** What the server says about a form to this browser. */
const stateOf = (page: Page, form: string) =>
  page.evaluate(async (path) => (await fetch(path)).status, `/api/visitor/forms/${form}`);

/** What the page asks about its form, whose name only the page has. */
const LOOK = /\/forms\/[\da-f-]{36}$/;

/** NEXT_PERSON: whatever the next person tries in this browser, there is no form. */
async function expectNothingLeft(context: BrowserContext, page: Page, about: string[]) {
  const looks = [
    () => page.reload(),
    () => page.goBack(),
    () => page.goForward(),
    () => page.goto(`${TABLET}/`),
  ];
  for (const look of looks) {
    await look();
    if (page.url().startsWith(TABLET)) {
      await expectHeading(page, NEUTRAL);
    }
    for (const fact of about) {
      await expect(page.locator('body')).not.toContainText(fact);
    }
  }
  const second = await context.newPage();
  await second.goto(TABLET);
  await expectHeading(second, NEUTRAL);
  await second.close();
}

/** At 200% zoom and on a phone, nothing is wider than the page. */
async function expectReadableWhenNarrow(page: Page) {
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

/** On the smallest phone, all of it can be seen, with some room around it. */
async function expectInside(page: Page, dialog: Locator) {
  const size = page.viewportSize();
  await page.setViewportSize({ width: 320, height: 568 });
  const box = await dialog.boundingBox();
  expect(box?.x).toBeGreaterThanOrEqual(8);
  expect((box?.x ?? 0) + (box?.width ?? 0)).toBeLessThanOrEqual(312);
  expect(box?.y).toBeGreaterThanOrEqual(0);
  expect((box?.y ?? 0) + (box?.height ?? 0)).toBeLessThanOrEqual(568);
  if (size) {
    await page.setViewportSize(size);
  }
}

/** A line in the box, from point to point, as parts of its width and height. One point is a dot. */
async function drawLine(page: Page, line: readonly (readonly [number, number])[]) {
  const pad = page.getByRole('img', { name: /box/ });
  await pad.scrollIntoViewIfNeeded();
  if (page.context().browser()?.browserType().name() === 'webkit') {
    // The mouse of Playwright's WebKit misses its targets on some Macs.
    await pad.evaluate((element, points) => {
      const { left, top, width, height } = element.getBoundingClientRect();
      element.setPointerCapture = () => undefined;
      const send = (type: string, [x, y]: readonly [number, number] = [0, 0]) =>
        element.dispatchEvent(
          new PointerEvent(type, {
            ...{ bubbles: true, pointerId: 1, isPrimary: true, button: 0 },
            ...{ clientX: left + x * width, clientY: top + y * height },
          }),
        );
      send('pointerdown', points[0]);
      points.slice(1).forEach((point) => send('pointermove', point));
      send('pointerup', points.at(-1));
    }, line);
    return;
  }
  const box = await pad.boundingBox();
  const move = ([x, y]: readonly [number, number]) =>
    page.mouse.move((box?.x ?? 0) + x * (box?.width ?? 0), (box?.y ?? 0) + y * (box?.height ?? 0), {
      steps: 5,
    });
  for (const [place, point] of line.entries()) {
    await move(point);
    if (place === 0) {
      await page.mouse.down();
    }
  }
  await page.mouse.up();
}

/** In two lines. */
async function draw(page: Page) {
  await drawLine(page, [
    [0.1, 0.7],
    [0.5, 0.2],
  ]);
  await drawLine(page, [
    [0.3, 0.3],
    [0.8, 0.6],
  ]);
}

/** The file that Staff save, as anybody can open it later: without our program. */
async function saveSigned(staff: Page): Promise<{ name: string; content: string }> {
  const [file] = await Promise.all([
    staff.waitForEvent('download'),
    button(staff, 'Save the signed form').press('Enter'),
  ]);
  return { name: file.suggestedFilename(), content: readFileSync(await file.path(), 'utf8') };
}

/** A practice with one form to sign, its Request in front of Staff, and a tablet or a phone. */
async function begin(
  browser: Browser,
  project: string,
  mode: Mode,
  part: string,
  device?: BrowserContextOptions,
) {
  const label = `${project} ${mode} ${part}`;
  const patient = `Zoë Reader ${label}`;
  const { context, page: staff, mistakes } = await open(browser, mode);
  const tablet = await open(browser, mode, device);
  // Its name has no word for a device, because the pages of a phone are searched for them.
  const practice = newPractice(`Banksia ${label} Clinic`);
  const person = newPerson(practice, `Una Tablet ${label}`, 'STAFF');
  const pack = newPack(practice.id, person.email, patient, label);
  const [platypus = '', lorikeet = ''] = pack.oldPractices;
  await signInAs(context, person);
  await staff.goto(`${STAFF}/requests/${pack.request}`);
  await expect(staff.getByRole('heading', { name: 'Signature' })).toBeVisible();
  return {
    ...{ staff, tablet, page: tablet.page, practice, pack, patient, platypus, lorikeet },
    about: [patient, platypus, lorikeet, practice.name],
    end: async () => {
      expect(mistakes).toEqual([]);
      expect(tablet.mistakes).toEqual([]);
      await context.close();
      await tablet.context.close();
    },
  };
}

/** When a time of up to 15 seconds is over, which is longer than a page has otherwise. */
const expectAtItsEnd = (page: Page, title: string) =>
  expect(page.getByRole('heading', { level: 1 })).toHaveText(title, { timeout: 30_000 });

/**
 * The size and the touch screen of a phone, with the engine of its browser. No real phone: that needs
 * a person. Firefox can't imitate one, so there it is only the size.
 */
function phoneOf(browser: Browser): BrowserContextOptions {
  const name = browser.browserType().name();
  if (name === 'firefox') {
    return { viewport: { width: 360, height: 640 }, hasTouch: true };
  }
  return devices[name === 'webkit' ? 'iPhone 15' : 'Pixel 7'];
}

const turned = ({ width, height }: { width: number; height: number }) => ({
  width: height,
  height: width,
});

const sizeOf = (page: Page) => {
  const size = page.viewportSize();
  if (!size) {
    throw new Error('The page has no size');
  }
  return size;
};

/** A page of a phone grows with what is too wide, so it is compared with the screen. */
async function expectNotWider(page: Page) {
  const whole = await page.evaluate(() => document.documentElement.scrollWidth);
  expect(whole).toBeLessThanOrEqual(sizeOf(page).width);
}

/** The narrowest phone, with text of twice the size. */
async function expectReadableWhenLarge(page: Page) {
  const size = sizeOf(page);
  await page.setViewportSize({ width: 320, height: 568 });
  await expectNotWider(page);
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '200%';
  });
  await expectNotWider(page);
  await expectAccessible(page);
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '';
  });
  await page.setViewportSize(size);
}

/** A phone that somebody owns is never called a tablet, also in what is hidden for now. */
const expectNoTablet = (page: Page) => expect(page.locator('body')).not.toContainText(/tablet/i);

const scrolled = (page: Page) => page.evaluate(() => window.scrollY);

/** As a person moves the page: with the wheel, or in the WebKit of a phone, which has none, by key. */
async function scrollOn(page: Page) {
  if (page.context().browser()?.browserType().name() === 'webkit') {
    await page.keyboard.press('ArrowDown');
  } else {
    await page.mouse.wheel(0, 60);
  }
  await page.waitForTimeout(50);
}

/**
 * The keyboard of a phone leaves about this much of the page. Both can be reached there from its top.
 *
 * @param places from the top down
 */
async function expectReachableAboveTheKeyboard(page: Page, ...places: Locator[]) {
  const size = sizeOf(page);
  await page.setViewportSize({ width: size.width, height: 300 });
  await page.evaluate(() => {
    (document.activeElement as HTMLElement | null)?.blur();
    window.scrollTo(0, 0);
  });
  for (const place of places) {
    await expect(async () => {
      if (!(await isWhollySeen(place))) {
        await scrollOn(page);
      }
      expect(await isWhollySeen(place)).toBe(true);
    }).toPass({ intervals: [10], timeout: 15_000 });
  }
  expect(await scrolled(page)).toBeGreaterThan(0);
  await page.setViewportSize(size);
}

const isWhollySeen = (place: Locator) =>
  place.evaluate((element) => {
    const { top, bottom } = element.getBoundingClientRect();
    return top >= 0 && bottom <= window.innerHeight;
  });

/**
 * With a finger, as only Chromium can be told to. The page must not move under it, although it would
 * beside the box.
 */
async function drawWithAFinger(page: Page) {
  const size = sizeOf(page);
  await page.setViewportSize({ width: size.width, height: 420 });
  const pad = page.getByRole('img', { name: /box/ });
  await pad.evaluate((element) => {
    // So that most of the rest is below.
    element.scrollIntoView({ block: 'end' });
  });
  const finger = await page.context().newCDPSession(page);
  const send = (type: 'touchStart' | 'touchMove' | 'touchEnd', ...touchPoints: object[]) =>
    finger.send('Input.dispatchTouchEvent', {
      type,
      touchPoints: touchPoints as { x: number; y: number }[],
    });
  /** Upwards, which would show more of the end of the page. */
  const move = async (x: number, from: number, to: number) => {
    await send('touchStart', { x, y: from });
    for (let step = 1; step <= 8; step++) {
      await send('touchMove', { x: x + step * 5, y: from + ((to - from) * step) / 8 });
    }
    await send('touchEnd');
    await page.waitForTimeout(300);
  };
  const lines = async () =>
    ((await pad.locator('path').getAttribute('d')) ?? '').split('M').slice(1);
  const box = await pad.boundingBox();
  if (!box) {
    throw new Error('There is no box');
  }
  const before = await lines();
  const place = await scrolled(page);
  const room = await page.evaluate(
    () => document.documentElement.scrollHeight - window.innerHeight - window.scrollY,
  );
  expect(room).toBeGreaterThan(box.height);
  await move(box.x + box.width * 0.4, box.y + box.height * 0.9, box.y + box.height * 0.1);
  expect(await scrolled(page)).toBe(place);
  const after = await lines();
  expect(after.slice(0, -1)).toEqual(before);
  // Where it began, and several more points, of two numbers each.
  expect((after.at(-1)?.match(/\d+/g) ?? []).length).toBeGreaterThan(6);
  await move(box.x + box.width * 0.4, box.y - 20, box.y - 120);
  expect(await scrolled(page)).toBeGreaterThan(place);
  expect(await lines()).toEqual(after);
  await finger.detach();
  await page.setViewportSize(size);
}

for (const mode of MODES) {
  test(`the form on the tablet in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, page, practice, pack, patient, platypus, lorikeet, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Read',
    );

    await test.step('a practice that nobody checked has no code', async () => {
      await button(staff, 'Practice tablet').press('Enter');
      await expect(staff.getByText(/nobody has checked your practice/)).toBeVisible();
      await expectAccessible(staff);
      check(practice);
    });

    await test.step('a code that was replaced opens nothing', async () => {
      const first = await showCode(staff, 'Practice tablet');
      await expect(staff.getByText('It works for 10 more minutes at most.')).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await showCode(staff, 'Practice tablet');
      await page.goto(first);
      await expectScreen(page, "This code doesn't work", mode);
      expect(page.url()).toBe(`${TABLET}/`);
    });

    await test.step('the form is asked for once more when the server is away', async () => {
      const address = await showCode(staff, 'Practice tablet');
      await page.route('**/forms/open', (route) => route.abort());
      // Another address, because only a new part after "#" loads nothing again.
      await page.goto('about:blank');
      await page.goto(address);
      await expect(page.getByRole('status')).toHaveText(PROBLEM);
      await expectScreen(page, 'Opening the form', mode);
      await page.unroute('**/forms/open');
      await button(page, 'Try again').press('Enter');
      await expectScreen(page, BIRTH, mode);
    });

    await test.step('only the right date of birth shows anything', async () => {
      expect(page.url()).toBe(`${TABLET}/`);
      await expect(staff.getByText(/It waits for the date of birth/)).toBeVisible();
      await expect(staff.getByRole('img', { name: /^QR code/ })).toHaveCount(0);
      for (const fact of about) {
        await expect(page.locator('body')).not.toContainText(fact);
      }
      await give(page, '24/4/1961');
      await expect(page.getByText(/ask the staff to check what they typed/)).toBeVisible();
      await expect(birth(page)).toBeFocused();
      await expectAccessible(page);
      await expectReadableWhenNarrow(page);
      await give(page, RIGHT);
      await expectScreen(page, FORM, mode);
    });

    await test.step('the form can be read by everybody', async () => {
      const body = page.getByRole('main');
      for (const fact of [
        ...[patient, `Before ${patient}`, '23 April 1961', '0491 570 006'],
        ...[`will ask ${platypus} in Dubbo, NSW`, `will ask ${lorikeet} in Dubbo, NSW`],
        ...['separate company', 'may charge a fee', 'never asks you for money'],
        `Please phone ${practice.name} on (02) 5550 9876`,
      ]) {
        await expect(body).toContainText(fact);
      }
      await expect(body).not.toContainText(/February|2027/);
      expect(await page.title()).toBe('FilesAcross');
      await expectReadableWhenNarrow(page);
      await expect(staff.getByText(/somebody is reading it/)).toBeVisible();
      const stored = await page.evaluate(() => localStorage.length + sessionStorage.length);
      expect(stored).toBe(0);
      expect(await page.evaluate(() => document.cookie)).toBe('');
      expect(await page.evaluate(() => JSON.stringify(history.state))).toBe('null');
    });

    await test.step('a change by Staff is said and shown', async () => {
      inDatabase(
        'UPDATE transfers.signing_pack SET version = version + 1, patient_phone = ' +
          `'0491570157' WHERE id = '${pack.id}'`,
      );
      await expect(page.getByText(/changed something on this form/)).toBeFocused();
      await expect(page.getByText('0491 570 157')).toBeVisible();
      await expectAccessible(page);
    });

    await end();
  });

  test(`the time of the form on the tablet in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Time',
    );

    check(practice);
    await page.goto(await showCode(staff, 'Practice tablet'));
    await give(page, RIGHT);
    await expectHeading(page, FORM);

    await test.step('"I need more time" keeps it open, and without it the form closes', async () => {
      endIn(pack, 50);
      const warning = page.getByRole('dialog', { name: 'Do you need more time?' });
      await expect(warning).toBeVisible();
      await expect(button(page, 'I need more time')).toBeFocused();
      await expect(warning).toHaveAccessibleDescription(/close in less than 1 minute/);
      await expectReadableWhenNarrow(page);
      await expectInside(page, warning);
      await page.keyboard.press('Enter');
      await expect(warning).toHaveCount(0);
      await expectHeading(page, FORM);

      // So that the page has no news any more, which would give it new time.
      await page.waitForResponse((answer) => LOOK.test(answer.url()));
      endIn(pack, 12);
      await expect(warning).toBeVisible();
      await expectAtItsEnd(page, 'The form has closed');
      await expect(staff.getByText(/because its time was over/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('nothing puts the end off after the longest time', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      inDatabase(
        "UPDATE core.visitor_session SET started_at = now() - interval '59 minutes 10 seconds'," +
          " ends_at = now() + interval '50 seconds' WHERE grant_id IN" +
          ` (SELECT id FROM core.access_grant WHERE subject_id = '${pack.id}')`,
      );
      const last = page.getByRole('dialog', { name: 'This form will close soon' });
      await expect(last).toBeVisible();
      await expect(button(page, 'I need more time')).toHaveCount(0);
      await expectReadableWhenNarrow(page);
      await expectInside(page, last);
      await button(page, 'Go on').press('Enter');
      await expect(last).toHaveCount(0);
      await expect(page.getByText(patient).first()).toBeVisible();
    });

    await test.step('nothing stays when a form that is open is loaded again', async () => {
      await page.reload();
      await expectHeading(page, NEUTRAL);
      await expect(staff.getByText(/closed on the tablet without a signature/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await expect(staff.getByText(/somebody is reading it/)).toBeVisible();
      await page.goto('about:blank');
      await page.goBack();
      await expectHeading(page, NEUTRAL);
      await expect(staff.getByText(/closed on the tablet without a signature/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('the page closes the form at its end also without the server', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      endIn(pack, 12);
      await expect(page.getByRole('dialog')).toBeVisible();
      await page.route(LOOK, (route) => route.abort());
      await expectAtItsEnd(page, 'One moment');
      await expect(page.locator('body')).not.toContainText(patient);
      await expect(page.getByRole('status')).toHaveText(PROBLEM);
      await expectScreen(page, 'One moment', mode);
      await page.unroute(LOOK);
      await expectScreen(page, 'The form has closed', mode);
      await expectNothingLeft(tablet.context, page, about);
    });

    await end();
  });

  test(`the ends of the form on the tablet in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Ends',
    );

    check(practice);

    await test.step('something that is not right, with the keyboard only', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await expectHeading(page, BIRTH);
      await tabTo(page, birth(page));
      await page.keyboard.type(RIGHT);
      await page.keyboard.press('Enter');
      await expectHeading(page, FORM);
      await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
      await tabTo(page, button(page, "Something isn't right"));
      await page.keyboard.press('Enter');
      await expectScreen(page, "What isn't right?", mode);
      await expectReadableWhenNarrow(page);
      await tabTo(page, page.getByRole('radio', { name: 'A name' }));
      await page.keyboard.press('ArrowDown');
      await expect(page.getByRole('radio', { name: 'The date of birth' })).toBeChecked();
      await tabTo(page, button(page, 'Close the form and tell the staff'));
      await page.keyboard.press('Enter');
      await expectScreen(page, 'Thank you', mode);
      await expect(staff.getByText('Needs correcting')).toBeVisible();
      await expect(
        staff.getByText("Whoever read the form says that the date of birth isn't right."),
      ).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await expectNothingLeft(tablet.context, page, about);
      await expect(link(staff, 'Correct the details')).toHaveAttribute(
        'href',
        `/prepare/${pack.id}`,
      );
    });

    await test.step('five wrong dates lock it', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await expect(staff.getByText('Needs correcting')).toHaveCount(0);
      for (let count = 0; count < 5; count++) {
        await expect(button(page, 'Show the form')).toBeVisible();
        await give(page, `${String(count + 1)}/5/1962`);
        await expect(
          page.getByText(/ask the staff to check what they typed|Too many tries/),
        ).toBeVisible();
        await expect(button(page, 'Checking')).toHaveCount(0);
      }
      await expectScreen(page, 'Too many tries', mode);
      await expect(staff.getByText(/too many wrong dates of birth/).first()).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('a new code replaces the form that is open, in the same page too', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await expect(staff.getByText(/somebody is reading it/)).toBeVisible();
      const next = await showCode(staff, 'Practice tablet');
      await expectScreen(page, 'This form is closed', mode);
      await expectNothingLeft(tablet.context, page, about);
      // Only the part after "#" is another one, so the page isn't loaded again.
      await page.goto(next);
      await expectHeading(page, BIRTH);
      expect(page.url()).toBe(`${TABLET}/`);
    });

    await test.step('after a lost "Sign", nobody says that nothing was signed', async () => {
      await give(page, RIGHT);
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectHeading(page, SIGNATURE);
      await draw(page);
      await page.route('**/forms/*/sign', (route) => route.abort());
      await button(page, 'Sign').press('Enter');
      await expect(page.getByText(/don't know yet whether the form was signed/)).toBeFocused();
      await page.unroute('**/forms/*/sign');
      const next = await showCode(staff, 'Practice tablet');
      await expectScreen(page, 'This form is closed', mode);
      await expect(page.getByText(/^We can't say here whether it is signed/)).toBeVisible();
      await expect(page.locator('body')).not.toContainText('Nothing was signed');
      await expectNothingLeft(tablet.context, page, about);
      await page.goto(next);
      await expectHeading(page, BIRTH);
    });

    await test.step('a suspended practice shows no form', async () => {
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      inDatabase(`UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '${practice.id}'`);
      await expectScreen(page, "This form can't be used now", mode);
      await expectNothingLeft(tablet.context, page, about);
      await expectScreen(page, NEUTRAL, mode);
    });

    await end();
  });

  test(`a drawn signature on the tablet in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, patient, platypus, lorikeet, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Drawn',
    );
    check(practice);

    await test.step('comes after a yes to the name and the date of birth', async () => {
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await button(page, 'Go on to sign').press('Enter');
      await expectScreen(page, 'Is this right?', mode);
      await expect(page.getByText(patient)).toBeVisible();
      await expect(page.getByText('23 April 1961')).toBeVisible();
      await expectReadableWhenNarrow(page);
      await button(page, "No, something isn't right").press('Enter');
      await expectHeading(page, "What isn't right?");
      await button(page, 'Go back to the form').press('Enter');
      await expectHeading(page, FORM);
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectScreen(page, SIGNATURE, mode);
      await expect(page.getByText(/^I agree to what this form says/)).toBeVisible();
    });

    await test.step('a dot is no signature', async () => {
      await drawLine(page, [[0.5, 0.5]]);
      await button(page, 'Sign').press('Enter');
      await expect(page.getByText('Please draw your signature in the box.')).toBeFocused();
      await button(page, 'Clear the box').press('Enter');
      await expect(page.getByRole('img', { name: 'The box is empty' })).toBeVisible();
    });

    await test.step('a lost "Sign" never says that nothing is signed, also at 200% zoom', async () => {
      const size = page.viewportSize();
      await page.setViewportSize({ width: 640, height: 400 });
      await draw(page);
      await page.route('**/forms/*/sign', (route) => route.abort());
      await button(page, 'Sign').press('Enter');
      await expect(page.getByText(/don't know yet whether the form was signed/)).toBeFocused();
      await expect(page.getByRole('img', { name: 'There is a drawing in the box' })).toBeVisible();
      await expectReadableWhenNarrow(page);
      await page.unroute('**/forms/*/sign');
      if (size) {
        await page.setViewportSize(size);
      }
    });

    await test.step('Sign ends the form also when only the answer is lost, and nothing stays', async () => {
      let status = 0;
      await page.route('**/forms/*/sign', async (route) => {
        status = (await route.fetch()).status();
        await route.abort();
      });
      await button(page, 'Sign').press('Enter');
      await expectScreen(page, THANKS, mode);
      expect(status).toBe(204);
      await page.unroute('**/forms/*/sign');
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('Staff see it at once, and save exactly what was signed', async () => {
      await expect(staff.getByRole('heading', { name: 'Signed form' })).toBeVisible();
      await expect(staff.getByText('Ready to send', { exact: true })).toBeVisible();
      await expect(staff.getByText(/^Signed with a drawn signature on /)).toBeVisible();
      await expect(
        staff.getByText('The patient signed the form on the tablet, with a drawn'),
      ).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await expectReadableWhenNarrow(staff);
      const { name, content } = await saveSigned(staff);
      expect(name).toMatch(/^signed-form-[A-Z\d]{3}-[A-Z\d]{3}\.html$/);
      for (const fact of [patient, platypus, lorikeet, practice.name, '23 April 1961']) {
        expect(content).toContain(fact);
      }
      expect(content).toMatch(/<path d="M\d+ \d+L[^"]+M\d+ \d+L[^"]+"/);
      expect(content).not.toMatch(/<script|\bon\w+=/i);
      await expect(staff.getByText('Your browser saves the file now.')).toBeVisible();

      const reader = await tablet.context.newPage();
      await reader.setContent(content);
      await expectNoViolations(reader);
      await expect(reader.getByRole('img', { name: 'The drawn signature' })).toBeVisible();
      await reader.close();
    });

    await end();
  });

  test(`a typed signature on the tablet in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Typed',
    );
    check(practice);

    await test.step('needs only the keyboard, also at 200% zoom', async () => {
      await page.setViewportSize({ width: 640, height: 400 });
      await page.goto(await showCode(staff, 'Practice tablet'));
      await expectHeading(page, BIRTH);
      await tabTo(page, birth(page));
      await page.keyboard.type(RIGHT);
      await page.keyboard.press('Enter');
      await expectHeading(page, FORM);
      await tabTo(page, button(page, 'Go on to sign'));
      await page.keyboard.press('Enter');
      await expectHeading(page, 'Is this right?');
      await tabTo(page, button(page, 'Yes, this is right'));
      await page.keyboard.press('Enter');
      await expectHeading(page, SIGNATURE);
      const typing = page.getByRole('radio', { name: 'Type my name' });
      await tabTo(page, page.getByRole('radio', { name: 'Draw my signature' }));
      await page.keyboard.press('ArrowDown');
      await expect(typing).toBeChecked();
    });

    const name = page.getByRole('textbox', { name: 'Your full name, as it is on this form' });
    const mine = page.getByRole('checkbox', { name: 'This is my signature' });

    await test.step('everything that is missing is said at once', async () => {
      await tabTo(page, name);
      await page.keyboard.type('Somebody Else');
      await page.keyboard.press('Enter');
      const news = page.getByText(/isn't the name on the form.*Please tick the box/);
      await expect(news).toBeFocused();
      await expect(name).toHaveValue('Somebody Else');
      await expectReadableWhenNarrow(page);
      await expectAccessible(page);
      await name.fill(secret(patient));
      await tabTo(page, mine);
      await page.keyboard.press('Space');
      await expect(mine).toBeChecked();
    });

    await test.step('a change by Staff leads back to the form', async () => {
      inDatabase(
        'UPDATE transfers.signing_pack SET version = version + 1, patient_phone = ' +
          `'0491570157' WHERE id = '${pack.id}'`,
      );
      await expect(page.getByText(/changed something on this form/)).toBeFocused();
      await tabTo(page, button(page, 'Go on to sign'));
      await page.keyboard.press('Enter');
      await tabTo(page, button(page, 'Yes, this is right'));
      await page.keyboard.press('Enter');
      await expectHeading(page, SIGNATURE);
      await tabTo(page, page.getByRole('radio', { name: 'Draw my signature' }));
      await page.keyboard.press('ArrowDown');
      await tabTo(page, name);
      await page.keyboard.type(patient);
      await tabTo(page, mine);
      await page.keyboard.press('Space');
      await tabTo(page, button(page, 'Sign'));
      await page.keyboard.press('Enter');
      await expectHeading(page, THANKS);
      await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
      await expectReadableWhenNarrow(page);
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('Staff read it with the details of that moment', async () => {
      await expect(staff.getByText(/^Signed with a typed name on /)).toBeVisible();
      const { content } = await saveSigned(staff);
      expect(content).toContain('0491 570 157');
      expect(content).toContain(`<b>Typed name</b><br />${patient}</p>`);
      expect(content).not.toContain('<svg');
      await staff.goto(`${STAFF}/prepare/${pack.id}`);
      await expect(staff.getByRole('heading', { name: 'Signed form' })).toBeVisible();
      await expectAccessible(staff);
    });

    await end();
  });

  test(`a signature on the patient's phone in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const phone = phoneOf(browser);
    const { staff, tablet, page, practice, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Phone',
      phone,
    );
    check(practice);
    const addresses: string[] = [];
    tablet.context.on('request', (request) => {
      addresses.push(request.url(), request.headers().referer ?? '');
    });
    let address = '';

    await test.step('a code that another app opened first says to ask for a new one', async () => {
      const first = await showCode(staff, 'Personal phone');
      await expect(staff.getByText(/scan this code with the camera of their phone/)).toBeVisible();
      await expect(staff.getByText('It works for 10 more minutes at most.')).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await expectReadableWhenNarrow(staff);
      // The app has cookies of its own.
      const app = await open(browser, mode, phone);
      await app.page.goto(first);
      await expectHeading(app.page, BIRTH);
      await page.goto(first);
      await expectScreen(page, "This code doesn't work", mode);
      await expect(page.getByText(/ask the staff to show a new code/)).toBeVisible();
      await expectNoTablet(page);
      // It took nothing from the one that has the form.
      await expectHeading(app.page, BIRTH);
      await expect(staff.getByText(/open on a personal phone. It waits for/)).toBeVisible();
      address = await showCode(staff, 'Personal phone');
      await expectHeading(app.page, 'This form is closed');
      await app.context.close();
    });

    await test.step('only the right date of birth shows anything', async () => {
      await page.goto('about:blank');
      await page.goto(address);
      await expectScreen(page, BIRTH, mode);
      expect(page.url()).toBe(`${TABLET}/`);
      for (const fact of about) {
        await expect(page.locator('body')).not.toContainText(fact);
      }
      await expectNoTablet(page);
      await expectReachableAboveTheKeyboard(page, birth(page), button(page, 'Show the form'));
      await expectReadableWhenLarge(page);
      await give(page, RIGHT);
      await expectScreen(page, FORM, mode);
      await expect(page.getByText(/please tell the staff/)).toBeVisible();
      await expectNoTablet(page);
      await expectReadableWhenLarge(page);
      await expect(staff.getByText(/phone, and somebody is reading it/)).toBeVisible();
      // Pulling the page down at its top doesn't load it again, which would close the form.
      const root = page.locator('html');
      await expect(root).toHaveCSS('overscroll-behavior-y', 'contain');
      expect(await scrolled(page)).toBe(0);
      await expect(async () => {
        await scrollOn(page);
        expect(await scrolled(page)).toBeGreaterThan(0);
      }).toPass({ timeout: 10_000 });
    });

    await test.step('the same address again in this browser asks for the date again', async () => {
      const second = await tablet.context.newPage();
      await second.goto(address);
      await expectHeading(second, BIRTH);
      await expectHeading(page, BIRTH);
      await second.close();
      await give(page, RIGHT);
      await expectHeading(page, FORM);
    });

    await test.step('the drawing stays when the phone is turned, and without a network', async () => {
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectScreen(page, SIGNATURE, mode);
      await expectReadableWhenLarge(page);
      await draw(page);
      if (browser.browserType().name() === 'chromium') {
        await drawWithAFinger(page);
      }
      const path = page.getByRole('img', { name: 'There is a drawing in the box' }).locator('path');
      const drawn = await path.getAttribute('d');
      const upright = sizeOf(page);
      await page.setViewportSize(turned(upright));
      const pad = page.getByRole('img', { name: 'There is a drawing in the box' });
      await pad.scrollIntoViewIfNeeded();
      // All of it can be seen, so nobody signs over an edge.
      await expect(pad).toBeInViewport({ ratio: 1 });
      await expectNotWider(page);
      await expectAccessible(page);
      expect(await path.getAttribute('d')).toBe(drawn);
      await page.setViewportSize(upright);

      await tablet.context.setOffline(true);
      // The details stay for a quarter of a minute without an answer, and then they are covered.
      await expectAtItsEnd(page, 'One moment');
      await expect(page.getByText(patient)).toBeHidden();
      await tablet.context.setOffline(false);
      await expectHeading(page, SIGNATURE);
      expect(await path.getAttribute('d')).toBe(drawn);
    });

    await test.step('Sign ends it, and Staff see it without a press', async () => {
      await button(page, 'Sign').press('Enter');
      await expectScreen(page, 'Thank you. You can close this page.', mode);
      await expectReadableWhenLarge(page);
      await expectNoTablet(page);
      await expect(staff.getByRole('heading', { name: 'Signed form' })).toBeVisible();
      await expect(staff.getByText('Ready to send', { exact: true })).toBeVisible();
      await expect(
        staff.getByText(/^Signed with a drawn .*, on a personal phone\.$/),
      ).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      const { content } = await saveSigned(staff);
      expect(content).toContain("<b>Device</b><br />The patient's own phone</p>");
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('nothing that was asked for names the code', () => {
      const token = address.split('=')[1] ?? '';
      expect(token).not.toBe('');
      expect(addresses.length).toBeGreaterThan(10);
      expect(addresses.filter((one) => one.includes(token) || one.includes('#form'))).toEqual([]);
    });

    await end();
  });

  test(`the ends of the form on the patient's phone in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Phone ends',
      phoneOf(browser),
    );
    check(practice);

    await test.step('the other device ends the form on the tablet, and its code', async () => {
      const shared = await open(browser, mode);
      await shared.page.goto(await showCode(staff, 'Practice tablet'));
      await give(shared.page, RIGHT);
      await expectHeading(shared.page, FORM);
      await expect(staff.getByText(/open on the tablet, and somebody/)).toBeVisible();
      const address = await showCode(staff, 'Personal phone');
      await expectHeading(shared.page, 'This form is closed');
      await expectNothingLeft(shared.context, shared.page, about);
      await shared.context.close();
      await page.goto(address);
      await expectHeading(page, BIRTH);
    });

    await test.step('it warns, also when the phone is turned, and then closes', async () => {
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      endIn(pack, 50);
      const warning = page.getByRole('dialog', { name: 'Do you need more time?' });
      await expect(warning).toBeVisible();
      await expectNoTablet(page);
      const upright = sizeOf(page);
      await page.setViewportSize(turned(upright));
      await expect(button(page, 'I need more time')).toBeInViewport({ ratio: 1 });
      await page.setViewportSize(upright);
      await expectInside(page, warning);
      await button(page, 'I need more time').press('Enter');
      await expect(warning).toHaveCount(0);
      await page.waitForResponse((answer) => LOOK.test(answer.url()));
      endIn(pack, 12);
      await expect(warning).toBeVisible();
      await expectAtItsEnd(page, 'The form has closed');
      await expectScreen(page, 'The form has closed', mode);
      await expectNoTablet(page);
      await expect(staff.getByText(/because its time was over/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('a form that is loaded again is closed, and says whom to ask', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Personal phone'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      const look = await page.waitForResponse((answer) => LOOK.test(answer.url()));
      const form = look.url().split('/').at(-1) ?? '';
      expect(await stateOf(page, form)).toBe(200);
      await page.reload();
      await expectHeading(page, NEUTRAL);
      await expect(
        page.getByText(/reading a form here, ask the staff for a new code/),
      ).toBeVisible();
      await expectNoTablet(page);
      await expect(
        staff.getByText('The form was closed on a personal phone without a signature.'),
      ).toBeVisible();
      // On the server too, for the browser that had it.
      expect(await stateOf(page, form)).toBe(401);
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('a browser without cookies keeps the code, and says what to do', async () => {
      const address = await showCode(staff, 'Personal phone');
      const blocked = await open(browser, mode, phoneOf(browser));
      await blocked.context.addInitScript(() => {
        Object.defineProperty(Navigator.prototype, 'cookieEnabled', { get: () => false });
      });
      await blocked.page.goto(address);
      await expectScreen(blocked.page, 'This browser blocks cookies', mode);
      await expect(blocked.page.getByText(/allow cookies for this page/)).toBeVisible();
      await expectReadableWhenLarge(blocked.page);
      await blocked.context.close();
      // Nobody used it up.
      await page.goto('about:blank');
      await page.goto(address);
      await expectHeading(page, BIRTH);

      // Another one says nothing, and forgets the cookie.
      await page.route('**/forms/open', async (route) => {
        const response = await route.fetch();
        const headers = response.headers();
        delete headers['set-cookie'];
        await tablet.context.clearCookies();
        await route.fulfill({ response, headers });
      });
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Personal phone'));
      await expectHeading(page, 'This form is closed');
      await expect(page.getByText(/or this browser blocks cookies/)).toBeVisible();
      await page.unroute('**/forms/open');
    });

    await test.step('a word without spaces widens nothing', async () => {
      const long = (word: string) => word.repeat(12);
      inDatabase(
        `UPDATE transfers.signing_pack SET patient_name = 'Zoë ${secret(long('Reader'))}',` +
          ` previous_name = '${secret(long('Before'))}',` +
          ` patient_email = '${secret(`${long('longer')}@patient.example`)}' WHERE id = '${pack.id}'`,
      );
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Personal phone'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await expectReadableWhenLarge(page);
      await button(page, 'Go on to sign').press('Enter');
      await expect(button(page, 'Yes, this is right')).toBeVisible();
      await expectReadableWhenLarge(page);
      await button(page, 'Yes, this is right').press('Enter');
      await expectHeading(page, SIGNATURE);
      await expectReadableWhenLarge(page);
      inDatabase(
        `UPDATE transfers.signing_pack SET patient_name = '${patient}' WHERE id = '${pack.id}'`,
      );
    });

    await test.step('five wrong dates lock it until there is a new code', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Personal phone'));
      for (let count = 0; count < 5; count++) {
        await expect(button(page, 'Show the form')).toBeVisible();
        await give(page, `${String(count + 1)}/5/1962`);
        await expect(
          page.getByText(/ask the staff to check what they typed|Too many tries/),
        ).toBeVisible();
        await expect(button(page, 'Checking')).toHaveCount(0);
      }
      await expectHeading(page, 'Too many tries');
      await expectNoTablet(page);
      await expect(staff.getByText(/too many wrong dates of birth/).first()).toBeVisible();
    });

    await test.step('a typed name can be signed above the keyboard', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, 'Personal phone'));
      await give(page, RIGHT);
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectHeading(page, SIGNATURE);
      await page.getByRole('radio', { name: 'Type my name' }).press('Space');
      const name = page.getByRole('textbox', { name: 'Your full name, as it is on this form' });
      await name.fill(secret(patient));
      await page.getByRole('checkbox', { name: 'This is my signature' }).press('Space');
      await expectReachableAboveTheKeyboard(page, name, button(page, 'Sign'));
      await expect(name).toHaveValue(patient);
    });

    await test.step('something that is not right is told to Staff', async () => {
      await button(page, 'Go back to the form').press('Enter');
      await button(page, "Something isn't right").press('Enter');
      await page.getByRole('radio', { name: 'A name' }).press('Space');
      await button(page, 'Close the form and tell the staff').press('Enter');
      await expectScreen(page, 'Thank you', mode);
      await expect(page.getByText(/Please speak to the staff/)).toBeVisible();
      await expect(staff.getByText('Needs correcting')).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await end();
  });
}

/** Story 7.1. */
const SIGNS_AT = 'Email address of whoever signs';
const KNOWN = 'Was this patient known to you before this request?';

/** Staff email the form, and the test reads the link in the email. */
async function emailForm(staff: Page, to: string): Promise<string> {
  await field(staff, SIGNS_AT).fill(secret(to));
  await button(staff, 'Email the form').press('Enter');
  await expect(staff.getByText('The form is on its way by email.')).toBeVisible();
  await expect(staff.getByText(`Emailed to ${to} by`)).toBeVisible();
  const address = await inEmailTo(to, /^(http\S+\/#sign=[\w-]{43})$/m);
  expect(address.startsWith(`${TABLET}/#sign=`)).toBe(true);
  secret(address.split('=')[1] ?? '');
  return address;
}

/** The page asks every half a minute how it stands, and when the network is back. */
const lookNow = (staff: Page) => staff.evaluate(() => window.dispatchEvent(new Event('online')));

/** A new page of the same browser, as an email opens it. */
async function follow(page: Page, address: string) {
  await page.goto('about:blank');
  await page.goto(address);
  await expectHeading(page, BIRTH);
}

for (const mode of MODES) {
  test(`a form from an email in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Athome',
      phoneOf(browser),
    );
    check(practice);
    const asked: string[] = [];
    tablet.context.on('request', (request) => {
      asked.push(request.url(), request.headers().referer ?? '');
    });
    /** Everything that is stored about the links to this form. */
    const stored = () =>
      fromDatabase(
        "SELECT string_agg(g::text || ' ' || f::text, ',' ORDER BY g.id) FROM core.access_grant g" +
          ` JOIN transfers.form_email f ON f.grant_id = g.id WHERE g.subject_id = '${pack.id}'`,
      );
    let address = '';

    await test.step('Staff email it to whoever signs', async () => {
      await expect(field(staff, SIGNS_AT)).toHaveValue(`p.${pack.id}@patient.example`);
      await expect(staff.getByText('Never say the date of birth on the phone.')).toBeVisible();
      address = await emailForm(staff, `athome.${project.name}.${mode}@patient.example`);
      await expect(staff.getByText('A new email ends the last link.')).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await expectReadableWhenNarrow(staff);
    });

    await test.step('opening the link ten times does nothing at all', async () => {
      const before = stored();
      expect(before).toContain(pack.id);
      for (let time = 0; time < 10; time++) {
        await follow(page, address);
      }
      expect(page.url()).toBe(`${TABLET}/`);
      expect(asked.filter((one) => one.includes('/api/visitor/forms'))).toEqual([]);
      expect(stored()).toBe(before);
      for (const fact of about) {
        await expect(page.locator('body')).not.toContainText(fact);
      }
      await expectNoTablet(page);
      await expectScreen(page, BIRTH, mode);
      await expectReadableWhenNarrow(page);
      await expectReadableWhenLarge(page);
    });

    await test.step('only the right date of birth shows anything', async () => {
      await tabTo(page, birth(page));
      await page.keyboard.type(secret('24/4/1961'));
      await page.keyboard.press('Enter');
      await expect(page.getByText(/If it's right, phone the practice/)).toBeVisible();
      await expect(birth(page)).toBeFocused();
      await expectScreen(page, BIRTH, mode);
      for (const fact of about) {
        await expect(page.locator('body')).not.toContainText(fact);
      }
      await give(page, RIGHT);
      await expectScreen(page, FORM, mode);
      await expect(page.getByText(/please phone the practice/)).toBeVisible();
      await expectNoTablet(page);
      await lookNow(staff);
      await expect(staff.getByText(/typed the right date of birth. It isn't signed/)).toBeVisible();
    });

    await test.step('the date is asked again after the page was loaded again', async () => {
      await page.reload();
      await expectHeading(page, NEUTRAL);
      await expect(page.getByText(/open the link in your email again/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
      await follow(page, address);
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await page.waitForResponse((answer) => LOOK.test(answer.url()));
    });

    await test.step('another browser takes it over', async () => {
      const other = await open(browser, mode);
      await other.page.goto(address);
      await give(other.page, RIGHT);
      await expectHeading(other.page, FORM);
      await expectHeading(page, 'This form is closed');
      await expect(page.getByText(/or it was opened somewhere else/)).toBeVisible();
      await expectNoTablet(page);
      await expectAccessible(page);
      await other.context.close();
    });

    await test.step('without anybody there it closes, and the link still works', async () => {
      await follow(page, address);
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      endIn(pack, 12);
      await expect(page.getByRole('dialog', { name: 'Do you need more time?' })).toBeVisible();
      await expectAtItsEnd(page, 'The form has closed');
      await expect(page.getByText(/open the link in your email again/)).toBeVisible();
      await expectScreen(page, 'The form has closed', mode);
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('Sign uses it up, and the file says where it was signed', async () => {
      await follow(page, address);
      await give(page, RIGHT);
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectHeading(page, SIGNATURE);
      await draw(page);
      await button(page, 'Sign').press('Enter');
      await expectScreen(page, 'Thank you. You can close this page.', mode);
      await expectNoTablet(page);
      await lookNow(staff);
      await expect(staff.getByRole('heading', { name: 'Signed form' })).toBeVisible();
      await expect(
        staff.getByText(/^Signed with .*on a device, from a link that was emailed\.$/),
      ).toBeVisible();
      const { content } = await saveSigned(staff);
      expect(content).toContain('From a link that was emailed');
      // Beside the check of the patient and beside the signed form, for a comparison.
      await expect(staff.getByText(`Emailed to athome.${project.name}.${mode}@`)).toHaveCount(2);
      await expectNothingLeft(tablet.context, page, about);
      await follow(page, address);
      await give(page, RIGHT);
      await expectScreen(page, "This link doesn't work", mode);
      await expectReadableWhenNarrow(page);
      await expectReadableWhenLarge(page);
      await expectNoTablet(page);
    });

    await test.step('Staff first say whether they knew the patient before', async () => {
      const how = staff.getByLabel('How did you check the patient?');
      await expect(staff.getByText('Never ask the patient to email a copy')).toBeVisible();
      await expect(how).toHaveCount(0);
      await staff.getByLabel(KNOWN).selectOption('Yes');
      await expect(how.getByRole('option')).toHaveCount(3);
      await staff.getByLabel(KNOWN).selectOption('No');
      await expect(how.getByRole('option')).toHaveCount(2);
      await expect(staff.getByText(/your own file isn't enough/)).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await how.selectOption('Photo ID seen');
      await staff.getByLabel('Where did you see the photo ID?').selectOption('On a video call');
      await button(staff, 'Record the check of the patient').press('Enter');
      await expect(staff.getByText('The check of the patient is recorded.')).toBeVisible();
    });

    await test.step('nothing that was asked for names the link', () => {
      const token = address.split('=')[1] ?? '';
      expect(token).not.toBe('');
      expect(asked.length).toBeGreaterThan(10);
      expect(asked.filter((one) => one.includes(token) || one.includes('#sign'))).toEqual([]);
    });

    await end();
  });

  test(`the ends of a form from an email in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Athome ends',
      phoneOf(browser),
    );
    check(practice);
    const to = `athome.ends.${project.name}.${mode}@patient.example`;

    await test.step('five wrong dates lock it for every browser', async () => {
      const address = await emailForm(staff, to);
      await follow(page, address);
      for (let count = 0; count < 5; count++) {
        await expect(button(page, 'Show the form')).toBeVisible();
        await give(page, `${String(count + 1)}/5/1962`);
        await expect(page.getByText(/If it's right, phone the|Too many tries/)).toBeVisible();
        await expect(button(page, 'Checking')).toHaveCount(0);
      }
      await expectScreen(page, 'Too many tries', mode);
      await expectReadableWhenNarrow(page);
      await expect(page.getByText(/Please phone the practice/)).toBeVisible();
      await expectNoTablet(page);
      const other = await open(browser, mode);
      await other.page.goto(address);
      await give(other.page, RIGHT);
      await expectHeading(other.page, 'Too many tries');
      await other.context.close();
      await lookNow(staff);
      await expect(staff.getByText(/Locked after too many wrong dates of birth/)).toBeVisible();
      await expectScreen(staff, 'Request', mode);
    });

    /** Each one goes to another address, so that the test finds its email. */
    const next = async (number: number) => emailForm(staff, `${String(number)}.${to}`);

    await test.step('something that is not right is told to Staff', async () => {
      await follow(page, await next(2));
      await give(page, RIGHT);
      await button(page, "Something isn't right").press('Enter');
      await page.getByRole('radio', { name: 'A name' }).press('Space');
      await button(page, 'Close the form and tell the staff').press('Enter');
      await expectScreen(page, 'Thank you', mode);
      await expect(page.getByText(/email you a new link/)).toBeVisible();
      await expectNoTablet(page);
      await lookNow(staff);
      await expect(staff.getByText('Needs correcting')).toBeVisible();
      await expect(staff.getByText(/so the link ended. Correct the details/)).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('a signature on the tablet ends it, and the open form too', async () => {
      const address = await next(3);
      await follow(page, address);
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await page.waitForResponse((answer) => LOOK.test(answer.url()));
      const shared = await open(browser, mode);
      await shared.page.goto(await showCode(staff, 'Practice tablet'));
      await give(shared.page, RIGHT);
      await expectHeading(shared.page, FORM);
      // Neither has ended the other.
      await page.waitForResponse((answer) => LOOK.test(answer.url()));
      await expectHeading(page, FORM);
      await button(shared.page, 'Go on to sign').press('Enter');
      await button(shared.page, 'Yes, this is right').press('Enter');
      await expectHeading(shared.page, SIGNATURE);
      await draw(shared.page);
      await button(shared.page, 'Sign').press('Enter');
      await expectHeading(shared.page, THANKS);
      await shared.context.close();
      await expectHeading(page, 'This form is closed');
      await follow(page, address);
      await give(page, RIGHT);
      await expectHeading(page, "This link doesn't work");
    });

    await end();
  });
}

/** Story 2.7. */
const HELPER = 'The full name of the person who helps you';
const PUT = 'Put this name on the form';
const WHO = 'Who signs this form?';
const CHECK = 'What did you see?';
const SIGNER_MISSING =
  'The check of who signed, and that they may sign for the patient, is missing.';
const PATIENT_MISSING = 'The check that this person is the patient is missing.';
const UNDER_18 = "This patient is under 18. Follow your clinic's rules about who can sign.";

/** By key, because the mouse of Playwright's WebKit misses its targets on some Macs. */
async function choose(box: Locator) {
  if (!(await box.isChecked())) {
    await box.press('Space');
  }
  await expect(box).toBeChecked();
}

/** With a typed name, which must be the one of whoever signs. */
async function signAs(page: Page, name: string) {
  await choose(page.getByRole('radio', { name: 'Type my name' }));
  await field(page, 'Your full name, as it is on this form').fill(name);
  await choose(page.getByRole('checkbox', { name: 'This is my signature' }));
  await button(page, 'Sign').press('Enter');
}

for (const mode of MODES) {
  test(`somebody helps the patient in ${mode}`, async ({ browser }, { project }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Helped',
    );
    check(practice);
    const helper = secret(`Bo Helper ${project.name} ${mode}`);

    await test.step('the form names the helper before it can be signed', async () => {
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await choose(page.getByRole('checkbox', { name: 'Someone is helping me' }));
      await button(page, PUT).press('Enter');
      await expect(page.getByText(/^Please type the full name of the person who/)).toBeVisible();
      await expect(field(page, HELPER)).toBeFocused();
      await expectReadableWhenNarrow(page);
      await field(page, HELPER).fill(helper);
      await page.keyboard.press('Enter');
      await expect(page.getByText(/^The form now says who is helping you/)).toBeFocused();
      await expect(
        page.getByText(`${helper} is helping ${patient} with this form. ${patient} signs it.`),
      ).toBeVisible();
      await expectScreen(page, FORM, mode);
      await expectReadableWhenNarrow(page);
    });

    await test.step('the patient signs', async () => {
      await button(page, 'Go on to sign').press('Enter');
      await expect(page.getByText(`${helper} is helping`)).toBeVisible();
      await button(page, 'Yes, this is right').press('Enter');
      await signAs(page, helper);
      await expect(page.getByText(/isn't the name on the form/)).toBeFocused();
      await signAs(page, patient);
      await expectScreen(page, THANKS, mode);
      await expectNothingLeft(tablet.context, page, [...about, helper]);
    });

    await test.step('Staff see who helped, and nothing is missing', async () => {
      await expect(staff.getByRole('heading', { name: 'Who helped the patient' })).toBeVisible();
      await expect(staff.getByText(helper, { exact: true })).toBeVisible();
      await expect(staff.getByText(/a typed name\. Somebody helped them\./)).toBeVisible();
      await expect(field(staff, CHECK)).toHaveCount(0);
      await expectScreen(staff, 'Request', mode);
      const { content } = await saveSigned(staff);
      expect(content).toContain(`${helper} is helping ${patient} with this form.`);
    });

    await end();
  });

  test(`a child signs alone, after Staff changed twice who signs, in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, patient, about, end } = await begin(
      browser,
      project.name,
      mode,
      'Alone',
    );
    check(practice);
    /** From another page, while the form is open. */
    const office = await staff.context().newPage();
    const change = async (isSomeoneElse: boolean) => {
      await office.goto(`${STAFF}/prepare/${pack.id}`);
      const box = office.getByRole('checkbox', { name: 'Someone else will sign' });
      await expect(box).toBeChecked({ checked: !isSomeoneElse });
      await box.press('Space');
      await expect(box).toBeChecked({ checked: isSomeoneElse });
      await button(office, 'Save the changes').press('Enter');
      await expect(office.getByText('The changes are saved.')).toBeVisible();
    };
    const toSign = async () => {
      await button(page, 'Go on to sign').press('Enter');
      await button(page, 'Yes, this is right').press('Enter');
      await expectHeading(page, 'Your signature');
    };

    await test.step('Staff are reminded, and nothing is held up', async () => {
      inDatabase(
        `UPDATE transfers.signing_pack SET date_of_birth = '2015-04-23' WHERE id = '${pack.id}'`,
      );
      await staff.reload();
      await expect(staff.getByText(UNDER_18)).toBeVisible();
      await page.goto(await showCode(staff, 'Practice tablet'));
      await give(page, '23/4/2015');
      await expectHeading(page, FORM);
      await expect(page.getByText(`${patient} is under 18.`)).toBeVisible();
      await toSign();
    });

    await test.step('somebody else must sign, and the page says so', async () => {
      await change(true);
      await expect(page.getByText(/changed something on this form/)).toBeFocused();
      await expectScreen(page, WHO, mode);
      await expect(button(page, 'Go on to sign')).toHaveCount(0);
    });

    await test.step('the child signs after all, and reads the form again', async () => {
      await change(false);
      await expect(page.getByText(/changed something on this form/)).toBeFocused();
      await expectScreen(page, FORM, mode);
      await office.close();
      await toSign();
      await signAs(page, patient);
      await expectScreen(page, THANKS, mode);
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('Staff see that the patient signed, and nothing is missing', async () => {
      await expect(staff.getByText(/^The patient signed the form on the tablet/)).toBeVisible();
      await expect(field(staff, CHECK)).toHaveCount(0);
      const { content } = await saveSigned(staff);
      expect(content).toContain(`${patient} is under 18.`);
    });

    await end();
  });

  for (const device of ['Practice tablet', 'Personal phone'] as const) {
    test(`somebody else signs, ${device}, in ${mode}`, async ({ browser }, { project }) => {
      test.setTimeout(300_000);
      const isPhone = device === 'Personal phone';
      const part = isPhone ? 'Mobile child' : 'Child';
      const { staff, tablet, page, practice, pack, patient, about, end } = await begin(
        browser,
        project.name,
        mode,
        part,
        isPhone ? phoneOf(browser) : undefined,
      );
      check(practice);
      const signer = secret(`Ada Signer ${project.name} ${mode} ${part}`);
      const email = secret(`ada.${pack.id}@home.example`);

      await test.step('Staff are reminded, and say that somebody else signs', async () => {
        inDatabase(
          `UPDATE transfers.signing_pack SET date_of_birth = '2015-04-23' WHERE id = '${pack.id}'`,
        );
        await staff.reload();
        await expect(staff.getByText(UNDER_18)).toBeVisible();
        await expect(button(staff, device)).toBeVisible();
        await expectScreen(staff, 'Request', mode);
        await staff.goto(`${STAFF}/prepare/${pack.id}`);
        await expect(staff.getByText(UNDER_18)).toBeVisible();
        await expectScreen(staff, 'Request details', mode);
        await choose(staff.getByRole('checkbox', { name: 'Someone else will sign' }));
        await expect(staff.getByText(UNDER_18)).toHaveCount(0);
        await button(staff, 'Save the changes').press('Enter');
        await expect(staff.getByText('The changes are saved.')).toBeVisible();
        await staff.goto(`${STAFF}/requests/${pack.request}`);
        await expect(staff.getByRole('heading', { name: 'Signature' })).toBeVisible();
        await expect(staff.getByText(UNDER_18)).toHaveCount(0);
      });

      await test.step('the signer says who that is before the form can be read', async () => {
        await page.goto(await showCode(staff, device));
        await give(page, '23/4/2015');
        await expectScreen(page, WHO, mode);
        await expect(page.getByText(`medical records of ${patient}, born`)).toBeVisible();
        await button(page, 'Show the form').press('Enter');
        await expect(page.getByText('Please type your full name.')).toBeVisible();
        await expect(page.getByText('Please choose as what you sign.')).toBeVisible();
        await expect(field(page, 'Your full name')).toBeFocused();
        await choose(page.getByRole('radio', { name: 'Someone else who may sign' }));
        await expect(field(page, 'What should the form say you are?')).toBeVisible();
        await (isPhone ? expectReadableWhenLarge(page) : expectReadableWhenNarrow(page));
        await choose(page.getByRole('radio', { name: 'A parent' }));
        await field(page, 'Your full name').fill(secret(`${signer}, licence PA1234567`));
        await button(page, 'Show the form').press('Enter');
        await expect(page.getByText(/^This seems to have the number of a document/)).toBeVisible();
        await expect(field(page, 'Your full name')).toBeFocused();
        await expect(page.getByText('Please type a phone number or an email')).toHaveCount(1);
        await expect(field(page, 'Your phone number')).toHaveAttribute('aria-invalid', 'true');
        await expect(field(page, 'Your email address')).toHaveAttribute('aria-invalid', 'true');
        await field(page, 'Your full name').fill(signer);
        await field(page, 'Your email address').fill(email);
        await expectScreen(page, WHO, mode);
        if (isPhone) {
          await expectNoTablet(page);
        }
      });

      await test.step('what is typed stays after a change by Staff', async () => {
        inDatabase(
          'UPDATE transfers.signing_pack SET version = version + 1, patient_phone = ' +
            `'0491570157' WHERE id = '${pack.id}'`,
        );
        await expect(page.getByText(/changed something on this form/)).toBeFocused();
        await expect(field(page, 'Your full name')).toHaveValue(signer);
        await button(page, 'Show the form').press('Enter');
      });

      await test.step('the form says who signs, for whom and as what', async () => {
        await expectScreen(page, FORM, mode);
        for (const words of [
          `${signer} signs this form for ${patient}, as a parent.`,
          `${patient} is under 18. Whoever is asked for the records may learn from this form where`,
          `Messages about these records go to ${signer}, and not to ${patient}.`,
        ]) {
          await expect(page.getByText(words)).toBeVisible();
        }
        await (isPhone ? expectReadableWhenLarge(page) : expectReadableWhenNarrow(page));
        await button(page, 'Go on to sign').press('Enter');
        await expect(page.getByText(`${signer} signs this form for`)).toBeVisible();
        // Messages go there, and nobody can correct it later.
        await expect(page.getByText(email, { exact: true })).toBeVisible();
        await expectAccessible(page);
        await (isPhone ? expectReadableWhenLarge(page) : expectReadableWhenNarrow(page));
        await button(page, 'Yes, this is right').press('Enter');
        await expect(page.getByText(/^I sign this form for .*, as a parent, and/)).toBeVisible();
        await signAs(page, patient);
        await expect(page.getByText(/isn't the name of whoever signs this form/)).toBeFocused();
        await signAs(page, signer);
        await expectScreen(page, isPhone ? 'Thank you. You can close this page.' : THANKS, mode);
        await expectNothingLeft(tablet.context, page, [...about, signer, email]);
      });

      await test.step('Staff see that a check is missing, and record it', async () => {
        await expect(
          staff.getByRole('heading', { name: 'Who signed for the patient' }),
        ).toBeVisible();
        await expect(staff.getByText(SIGNER_MISSING, { exact: true })).toBeVisible();
        await expect(staff.getByText(PATIENT_MISSING, { exact: true })).toBeVisible();
        await expect(
          staff.getByText(/^Somebody else signed the form for the patient/),
        ).toBeVisible();
        await expect(staff.locator('body')).not.toContainText(/the patient (has )?signed/i);
        await expectScreen(staff, 'Request', mode);
        await expectReadableWhenNarrow(staff);
        const refused = secret('Licence number 1234 5678');
        await field(staff, CHECK).fill(refused);
        await button(staff, 'Record the check').press('Enter');
        await expect(staff.getByText(/seems to have the number of a document/)).toBeVisible();
        await expect(field(staff, CHECK)).toBeFocused();
        await expect(field(staff, CHECK)).toHaveValue(refused);
        await expectAccessible(staff);
        await field(staff, CHECK).fill('Driver licence with the same name');
        await button(staff, 'Record the check').press('Enter');
        await expect(staff.getByText('The check is recorded.')).toBeFocused();
        await expect(staff.getByText(SIGNER_MISSING, { exact: true })).toHaveCount(0);
        // One of the two checks isn't enough.
        await expect(staff.getByText(PATIENT_MISSING, { exact: true })).toBeVisible();
        await expect(
          staff.getByText('The check of whoever signed for the patient was recorded.'),
        ).toBeVisible();
        await expectAccessible(staff);
      });

      await test.step('the patient is checked too, and then no check is missing', async () => {
        await staff
          .getByRole('combobox', { name: 'How did you check the patient?' })
          .selectOption('Photo ID seen');
        await staff
          .getByRole('combobox', { name: 'Where did you see the photo ID?' })
          .selectOption('On a video call');
        await button(staff, 'Record the check of the patient').press('Enter');
        await expect(staff.getByText('The check of the patient is recorded.')).toBeFocused();
        await expect(staff.getByText(PATIENT_MISSING, { exact: true })).toHaveCount(0);
        // Nobody has confirmed the address of this Old Practice, so it still can't be sent.
        await expect(staff.getByText("This Request can't be sent now:")).toBeVisible();
        await expect(button(staff, 'Send the Request')).toHaveCount(0);
        await expectAccessible(staff);
      });

      await test.step('the check can be corrected from the form of the Request', async () => {
        const { content } = await saveSigned(staff);
        expect(content).toContain(`${signer} signs this form for ${patient}, as a parent.`);
        expect(content).not.toMatch(/patient's own phone|patient signed/i);
        await staff.goto(`${STAFF}/prepare/${pack.id}`);
        await expect(button(staff, 'Correct the check')).toBeVisible();
        await expect(staff.getByText(/^Nothing with this signature can be sent/)).toHaveCount(0);
        await button(staff, 'Correct the check').press('Enter');
        await expect(field(staff, CHECK)).toBeFocused();
        await expectAccessible(staff);
        await button(staff, 'Close without changing it').press('Enter');
        await expect(button(staff, 'Correct the check')).toBeFocused();
        await button(staff, 'Correct the check').press('Enter');
        await field(staff, CHECK).fill('Passport with the same name');
        await button(staff, 'Record the check').press('Enter');
        await expect(staff.getByText('Passport with the same name')).toBeVisible();
        await expect(field(staff, CHECK)).toHaveCount(0);
        await expectScreen(staff, 'Request details', mode);
      });

      await end();
    });
  }
}

/** Story 2.8. */
const END = 'End this Request';
const WITHDRAW = 'Withdraw it, because the patient changed their mind';
const CLOSE = 'Close it for another reason';
const KEEP = 'Keep it as it is';
const REOPEN = 'Open this Request again';
const NO_UNDO = "You can't undo this. If the Request is needed after all, prepare a new one.";
/** Only what is closed can be opened again. */
const UNDO =
  'You can open it again until it is deleted, but not once the form is signed for the others.';

for (const mode of MODES) {
  // Once on each device.
  const isPhone = mode === 'dark';

  test(`a Request is closed and the other one withdrawn in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(300_000);
    const { staff, tablet, page, practice, pack, about, platypus, lorikeet, end } = await begin(
      browser,
      project.name,
      mode,
      'Stop',
      isPhone ? phoneOf(browser) : undefined,
    );
    check(practice);
    const note = secret(`Moved to an invented island ${project.name} ${mode}`);
    const heading = (name: string) => staff.getByRole('heading', { name, exact: true });
    const reason = staff.getByRole('combobox', { name: 'Reason' });
    const words = field(staff, 'What is the reason?');

    await test.step('the form is open', async () => {
      await page.goto('about:blank');
      await page.goto(await showCode(staff, isPhone ? 'Personal phone' : 'Practice tablet'));
      await give(page, RIGHT);
      await expectHeading(page, FORM);
      await expect(page.getByText(platypus).first()).toBeVisible();
      await expect(staff.getByText(/somebody is reading it/)).toBeVisible();
    });

    await test.step('each question says what happens, and keeps everything', async () => {
      await expect(heading(END)).toBeVisible();
      await expectAccessible(staff);
      await button(staff, WITHDRAW).press('Enter');
      await expect(heading('Withdraw this Request?')).toBeFocused();
      await expect(staff.getByText(NO_UNDO, { exact: true })).toBeVisible();
      await expect(staff.getByText(/^The same signature is for 1 other Request too/)).toBeVisible();
      await expectReadableWhenNarrow(staff);
      await button(staff, KEEP).press('Enter');
      await expect(button(staff, WITHDRAW)).toBeFocused();
      await button(staff, CLOSE).press('Enter');
      await expect(heading('Close this Request?')).toBeFocused();
      await expect(staff.getByText(UNDO, { exact: true })).toBeVisible();
      await expect(staff.getByText(/30 days after it ends, it is deleted for good/)).toBeVisible();
      await expectReadableWhenNarrow(staff);
      await button(staff, KEEP).press('Enter');
      await expect(button(staff, CLOSE)).toBeFocused();
    });

    await test.step('a reason is needed, and what was typed stays', async () => {
      await button(staff, CLOSE).press('Enter');
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText('Choose a reason.')).toBeVisible();
      await expect(reason).toBeFocused();
      await reason.selectOption({ label: 'Another reason' });
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText(/^Write what the reason is/)).toBeVisible();
      await expect(words).toBeFocused();
      await words.fill('a'.repeat(201));
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText(/^This is too long/)).toBeVisible();
      await expectAccessible(staff);
      await words.fill(note);
      await staff.route('**/close', (route) => route.abort());
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText(/^We can't say whether the Request has ended/)).toBeFocused();
      await expect(words).toHaveValue(note);
      await expect(reason).toHaveValue('OTHER');
      await expectAccessible(staff);
      await staff.unroute('**/close');
    });

    await test.step('the form goes on without the one that is closed', async () => {
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText('The Request is closed.')).toBeFocused();
      await expect(staff.getByText('Closed by your practice', { exact: true })).toBeVisible();
      await expect(staff.getByText(note)).toHaveCount(1);
      await expect(
        staff.getByText('The Request ended. Closed by your practice: Another reason.'),
      ).toBeVisible();
      await expect(heading(END)).toHaveCount(0);
      await expect(heading(REOPEN)).toBeVisible();
      await expect(
        staff.getByText(/^The same form is still waiting for a signature/),
      ).toBeVisible();
      await expectScreen(staff, 'Request', mode);
      await expect(page.getByText('The staff changed something on this form.')).toBeVisible();
      await expect(page.getByText(platypus)).toHaveCount(0);
      await expect(page.getByText(lorikeet).first()).toBeVisible();
      await expectHeading(page, FORM);
      await expect(page.locator('body')).not.toContainText(note);
    });

    await test.step('after the last one, nobody can sign', async () => {
      await staff.goto(`${STAFF}/requests/${pack.other}`);
      await button(staff, WITHDRAW).press('Enter');
      await expect(staff.getByText(/is for 1 other Request too/)).toHaveCount(0);
      await expect(staff.getByText(/it closes there, and can't be signed any more/)).toBeVisible();
      await expectAccessible(staff);
      await button(staff, 'Withdraw this Request').press('Enter');
      await expect(staff.getByText('The Request is withdrawn.')).toBeFocused();
      await expect(
        staff.getByText('Closed: the permission was withdrawn', { exact: true }),
      ).toBeVisible();
      await expect(heading(END)).toHaveCount(0);
      await expectScreen(staff, 'Request', mode);
      await expectScreen(page, 'This form is closed', mode);
      await expect(page.getByText('Nothing was signed. Please speak to the staff.')).toBeVisible();
      await expectNothingLeft(tablet.context, page, about);
      // What a patient withdrew is never opened again.
      await expect(heading("This Request can't be opened again")).toBeVisible();
      await expect(button(staff, 'Open it again')).toHaveCount(0);
    });

    await test.step('once the form is signed, the one that is closed stays closed', async () => {
      inDatabase(`UPDATE transfers.signing_pack SET signed_at = now() WHERE id = '${pack.id}'`);
      await staff.goto(`${STAFF}/requests/${pack.request}`);
      await expect(staff.getByText(/^It was closed before the form was signed/)).toBeVisible();
      await expect(button(staff, 'Open it again')).toHaveCount(0);
      await expectScreen(staff, 'Request', mode);
    });

    await end();
  });

  test(`a Request that was signed meanwhile is asked about again in ${mode}`, async ({ browser }, {
    project,
  }) => {
    const { staff, pack, end } = await begin(browser, project.name, mode, 'Stop signed');
    const question = (name: string) =>
      staff.locator('form').filter({ has: staff.getByRole('heading', { name, exact: true }) });
    /** What it says, without the fields. */
    const says = (name: string) => question(name).locator(':scope > p:not(:empty)');
    /** The patient, the Old Practice and the Reference. */
    const which = /^.+, .+, [2-9A-Z]{3}-[2-9A-Z]{3}$/;
    const noUndo =
      "You can't undo this. If the Request is needed after all, prepare a new one, which needs a new signature.";
    const signed = [
      'This Request is signed, so it stays in your finished Requests, with the signed form. Nothing about the patient is deleted.',
      'The same signature is for 1 other Request too. That one goes on unchanged.',
    ];

    await test.step('it changes while the question is open', async () => {
      await button(staff, CLOSE).press('Enter');
      await expect(says('Close this Request?').nth(2)).toHaveText(UNDO);
      await staff.getByRole('combobox', { name: 'Reason' }).selectOption({ index: 1 });
      inDatabase(
        `UPDATE transfers.signing_pack SET signed_at = now() WHERE id = '${pack.id}';` +
          ` UPDATE transfers.request SET status = 'READY_TO_SEND' WHERE pack_id = '${pack.id}'`,
      );
      await button(staff, 'Close this Request').press('Enter');
      await expect(
        staff.getByText(
          'Nothing was changed, because something happened to this Request meanwhile. Look at its' +
            ' status. If you still want to end it, choose again, and read what that does now.',
          { exact: true },
        ),
      ).toBeFocused();
      await expect(staff.getByText('Ready to send', { exact: true }).first()).toBeVisible();
      await expectAccessible(staff);
    });

    await test.step('both questions say what is true for a signed one', async () => {
      await button(staff, WITHDRAW).press('Enter');
      await expect(says('Withdraw this Request?')).toHaveText([
        which,
        "Withdraw it only if the patient changed their mind and doesn't give permission any more. If your practice has another reason, close the Request instead.",
        noUndo,
        ...signed,
      ]);
      await expectReadableWhenNarrow(staff);
      await button(staff, KEEP).press('Enter');
      await button(staff, CLOSE).press('Enter');
      await expect(says('Close this Request?')).toHaveText([
        which,
        'Close it if your practice has a reason of its own. If the patient changed their mind, withdraw the Request instead.',
        /^You can open it again before \d+ \w+ \d{4}, without a new signature\.$/,
        ...signed,
      ]);
      await expectReadableWhenNarrow(staff);
      await button(staff, 'Close this Request').press('Enter');
      await expect(staff.getByText('The Request is closed.')).toBeFocused();
      await expect(staff.getByText('Closed by your practice', { exact: true })).toBeVisible();
    });

    await end();
  });
}
