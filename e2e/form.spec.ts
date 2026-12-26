/**
 * Staff show a code, and the practice's tablet opens the form with it (Story 2.4). The Patient signs
 * there (Story 2.9), or on the own phone (Story 2.6).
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
import { button, expectScreen, link, MODES, open, type Mode } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';

const TABLET = setting('FILESACROSS_VISITOR_ORIGIN');
const NEUTRAL = 'FilesAcross';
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
  oldPractices: string[];
}

function newPack(practice: string, email: string, patient: string, label: string): Pack {
  const [id, request] = [randomUUID(), randomUUID()];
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
            ` status_since, created_at) VALUES ('${place ? randomUUID() : request}', '${practice}',` +
            ` '${id}', '${entry}', '${newReference()}', 'WAITING_FOR_SIGNATURE', now(), now());`
          );
        })
        .join(''),
  );
  return { id, request, oldPractices };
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

/** With the Tab key only, as somebody without a mouse. */
async function tabTo(page: Page, target: Locator) {
  // On a Mac, Safari leaves out buttons with Tab alone, as its users know it.
  const isSafari =
    page.context().browser()?.browserType().name() === 'webkit' && process.platform === 'darwin';
  await expect(async () => {
    await page.keyboard.press(isSafari ? 'Alt+Tab' : 'Tab');
    await expect(target).toBeFocused({ timeout: 200 });
  }).toPass({ intervals: [50], timeout: 15_000 });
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
      expect(await page.title()).toBe(NEUTRAL);
      await expectReadableWhenNarrow(page);
      await expect(staff.getByText(/the patient is reading it/)).toBeVisible();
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
      await expect(staff.getByText(/the patient is reading it/)).toBeVisible();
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
        staff.getByText("The patient says that the date of birth isn't right."),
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
      await expect(staff.getByText(/the patient is reading it/)).toBeVisible();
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
      const first = await showCode(staff, "Patient's phone");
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
      await expect(staff.getByText(/open on the patient's phone. It waits for/)).toBeVisible();
      address = await showCode(staff, "Patient's phone");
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
      await expect(staff.getByText(/phone, and the patient is reading it/)).toBeVisible();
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
        staff.getByText(/^Signed with a drawn .*, on the patient's phone\.$/),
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
      await expect(staff.getByText(/open on the tablet, and the patient/)).toBeVisible();
      const address = await showCode(staff, "Patient's phone");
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
      await page.goto(await showCode(staff, "Patient's phone"));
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
        staff.getByText("The form was closed on the patient's phone without a signature."),
      ).toBeVisible();
      // On the server too, for the browser that had it.
      expect(await stateOf(page, form)).toBe(401);
      await expectNothingLeft(tablet.context, page, about);
    });

    await test.step('a browser without cookies keeps the code, and says what to do', async () => {
      const address = await showCode(staff, "Patient's phone");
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
      await page.goto(await showCode(staff, "Patient's phone"));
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
      await page.goto(await showCode(staff, "Patient's phone"));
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
      await page.goto(await showCode(staff, "Patient's phone"));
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
      await page.goto(await showCode(staff, "Patient's phone"));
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
