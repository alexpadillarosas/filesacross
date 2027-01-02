/**
 * The Map with every open Request as a boat, beside the list of the same ones (Story 8.2), and what
 * opens beside it (Story 8.3).
 */
import { expect, type Page } from '@playwright/test';
import { randomInt, randomUUID } from 'node:crypto';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { PALETTES } from '../ui-tokens/src/palettes';
import { expectAccessible, setting } from './apps';
import { expectReadable } from './contrast';
import {
  checkCompletely,
  newPerson,
  newPractice,
  signInAs,
  type Person,
  type Practice,
} from './people';
import { button, expectScreen, field, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';
import { test } from './test';

const MAP = '#map-of-requests';
const OLD = /^This may be out of date/;
const NARROW = /^The Map needs a wider window/;
/** Each open status, with its words and its place on the Map. */
const STATUSES = [
  ['WAITING_FOR_SIGNATURE', 'Waiting for signature', 'before'],
  ['NEW_FROM_WEBSITE', 'New from website', 'before'],
  ['READY_TO_SEND', 'Ready to send', 'before'],
  ['SENT', 'Sent', 'there'],
  ['OPENED', 'Opened', 'there'],
  ['CANNOT_UPLOAD', "Can't upload", 'there'],
  ['REFUSED', 'Refused', 'there'],
  ['BEING_CHECKED', 'Being checked', 'between'],
  ['RECEIVED', 'Received', 'arrived'],
  ['NOT_COLLECTED', 'Not collected', 'arrived'],
] as const;
/** Somebody must phone. The one at Sent has no email here, so to the server it never left. */
const TO_PHONE = ['SENT', 'CANNOT_UPLOAD', 'REFUSED', 'NOT_COLLECTED'];

/** Without the rules for the next status, which the tests of the server look at. */
const change = (sql: string) => {
  inDatabase(`SET session_replication_role = replica; ${sql}`);
};

/** All browsers use the same Directory, so the names have the browser in them. */
function newOldPractice(name: string, suburb: string): string {
  const id = randomUUID();
  const phone = `025${String(randomInt(10_000_000)).padStart(7, '0')}`;
  change(
    'INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)' +
      ` VALUES ('${id}', '${name}', '${suburb}', 'NSW', '${phone}', 'https://listing.example/map', false)`,
  );
  return id;
}

/** By chance, because every Request of all browsers has one of its own. */
function newReference() {
  const letters = '2345679CDFGHJKMNPQRTVWXY';
  const six = Array.from({ length: 6 }, () => letters[randomInt(letters.length)]).join('');
  return `${six.slice(0, 3)}-${six.slice(3)}`;
}

function newRequest(
  practice: Practice,
  by: Person,
  entry: string,
  patient: string,
  status: string,
) {
  const [pack, request] = [randomUUID(), randomUUID()];
  const reference = newReference();
  change(
    'INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth, patient_email,' +
      ' someone_else_signs, form_id, prepared_by, prepared_at)' +
      ` SELECT '${pack}', '${practice.id}', '${secret(patient)}', '1961-04-23',` +
      ` '${secret(`patient.${pack}@patient.example`)}', false, '${randomUUID()}', id, now()` +
      ` FROM core.person WHERE email = '${by.email}';` +
      ' INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,' +
      ` status_since, created_at, sent_to, sent_mark) VALUES ('${request}', '${practice.id}', '${pack}',` +
      ` '${entry}', '${reference}', '${status}', now(), now(), '${secret(`records.${pack}@old.example`)}',` +
      ' gen_random_uuid())',
  );
  return { id: request, reference };
}
const setStatus = (request: string, status: string) => {
  change(`UPDATE transfers.request SET status = '${status}' WHERE id = '${request}'`);
};

const boats = (page: Page) => page.locator(`${MAP} [data-boat]`);
const boat = (page: Page, id: string) => page.locator(`${MAP} [data-boat="${id}"]`);
/** The parts of a boat after its names. Other ones would be between them or after them. */
const expectEndsWith = (page: Page, id: string, last: string[]) =>
  expect
    .poll(async () => {
      const parts = await boat(page, id).locator('a > span > span').allInnerTexts();
      return parts.slice(2).map((text) => text.replace(/, *$/, '').trim());
    })
    .toEqual(last);

/** Nothing lies on anything else, and nothing is outside of the Map or of the window. */
async function expectNothingCovered(page: Page) {
  const { problems, inner, whole } = await page.evaluate((selector) => {
    const map = document.querySelector(selector);
    const all = [...(map?.querySelectorAll('[data-boat] a, [id^="island-"], #own-island') ?? [])];
    const boxes = all.map((one) => ({
      box: one.getBoundingClientRect(),
      words: one.textContent,
    }));
    const around = map?.getBoundingClientRect() ?? new DOMRect();
    const found: string[] = [];
    boxes.forEach(({ box, words }, index) => {
      if (
        box.left < around.left ||
        box.right > around.right ||
        box.top < around.top ||
        box.bottom > around.bottom
      ) {
        found.push(`outside: ${words}`);
      }
      for (const other of boxes.slice(index + 1)) {
        const isApart =
          box.right <= other.box.left ||
          other.box.right <= box.left ||
          box.bottom <= other.box.top ||
          other.box.bottom <= box.top;
        if (!isApart) {
          found.push(`${words} and ${other.words}`);
        }
      }
    });
    return {
      problems: found,
      inner: window.innerWidth,
      whole: document.documentElement.scrollWidth,
    };
  }, MAP);
  expect(problems).toEqual([]);
  expect(whole).toBeLessThanOrEqual(inner);
}

/**
 * Where each boat is really drawn: the island that is nearest to it, and on which side of that, or of
 * the own one.
 */
const placesOf = (page: Page) =>
  page.evaluate((selector) => {
    const boxOf = (one: Element | null) => one?.getBoundingClientRect() ?? new DOMRect();
    const middle = ({ x, width }: DOMRect) => x + width / 2;
    const gap = (one: DOMRect, other: DOMRect) =>
      Math.hypot(
        Math.max(0, one.left - other.right, other.left - one.right),
        Math.max(0, one.top - other.bottom, other.top - one.bottom),
      );
    const own = boxOf(document.querySelector('#own-island'));
    const islands = [...document.querySelectorAll('[id^="island-"]')].map(({ id }) => ({
      id,
      box: boxOf(document.getElementById(id)),
    }));
    const sideOf = (box: DOMRect, island: DOMRect) => {
      if (Math.abs(middle(box) - middle(own)) < own.width) {
        return box.bottom <= own.top ? 'before' : box.top >= own.bottom ? 'arrived' : 'on it';
      }
      const [from, to] = [middle(island), middle(own)].sort((a, b) => a - b);
      const isBetween =
        (box.left >= island.right || box.right <= island.left) &&
        middle(box) > (from ?? 0) &&
        middle(box) < (to ?? 0);
      return isBetween ? 'between' : box.top >= island.bottom ? 'there' : 'nowhere';
    };
    return Object.fromEntries(
      [...document.querySelectorAll<HTMLElement>(`${selector} [data-boat]`)].map((one) => {
        const box = boxOf(one);
        const nearest = islands.sort((a, b) => gap(box, a.box) - gap(box, b.box))[0];
        const side = sideOf(box, nearest?.box ?? new DOMRect());
        return [one.dataset.boat ?? '', { island: nearest?.id, side }];
      }),
    );
  }, MAP);

const panelOf = (page: Page) => page.locator('[data-panel]');

/** The islands in the order of where they are, from the left and from the top. */
const islandsOf = (page: Page) =>
  page.evaluate(() => {
    const all = [...document.querySelectorAll('[id^="island-"]')].map((one) => ({
      id: one.id,
      box: one.getBoundingClientRect(),
    }));
    const by = (of: (box: DOMRect) => number) =>
      all.toSorted((a, b) => of(a.box) - of(b.box)).map(({ id }) => id);
    return { across: by(({ x }) => Math.round(x)), down: by(({ y }) => Math.round(y)) };
  });

/** The panel is beside the box of the Map, and inside of the window. */
async function expectBeside(page: Page) {
  const [map, panel] = await Promise.all([
    page.locator('#box-of-map').boundingBox(),
    panelOf(page).boundingBox(),
  ]);
  const width = await page.evaluate(() => document.documentElement.clientWidth);
  expect((map?.x ?? 0) + (map?.width ?? 0)).toBeLessThanOrEqual(panel?.x ?? 0);
  expect((panel?.x ?? 0) + (panel?.width ?? 0)).toBeLessThanOrEqual(width);
}

/** Counts what the page moves, and which boat it is. */
const noteMoves = (page: Page) =>
  page.addInitScript(() => {
    const moved: string[] = [];
    Object.assign(window, { moved });
    // eslint-disable-next-line @typescript-eslint/unbound-method -- it is called with its element
    const { animate } = Element.prototype;
    Element.prototype.animate = function (this: HTMLElement, ...options) {
      moved.push(this.dataset.boat ?? '');
      return animate.apply(this, options);
    };
  });
const movesOf = (page: Page) =>
  page.evaluate(() => (window as unknown as { moved: string[] }).moved);

for (const mode of MODES) {
  /** PLACE, SAME, SAME_NAMES, EMPTY, HIDE, LONG and NARROW. */
  test(`the Map shows the same Requests as the list in ${mode}`, async ({ browser }, {
    project,
  }) => {
    test.setTimeout(360_000);
    const label = `${project.name} ${mode}`;
    const pictures = join(setting('FILESACROSS_SCREENS'), '..', 'map');
    mkdirSync(pictures, { recursive: true });
    const { context, page, mistakes } = await open(browser, mode, {
      viewport: { width: 1366, height: 768 },
    });
    /** To look at. Only of Chromium, because WebKit adds a style for it that our own rules refuse. */
    const picture = async (name: string) => {
      if (project.name === 'running') {
        await page.screenshot({ path: join(pictures, `${label} ${name}.png`), fullPage: true });
      }
    };
    const practice = newPractice(`Mapped ${label} Clinic`);
    const staff = newPerson(practice, `Mel ${label}`, 'STAFF');
    await signInAs(context, staff);

    await test.step('without a Request it says how to start', async () => {
      await page.goto(STAFF);
      await expectHeading(page, 'Home');
      await link(page, 'Map').press('Enter');
      await expect(page.getByText(/^There is no open Request\. To start one/)).toBeVisible();
      await expect(page.locator('#own-island')).toContainText(practice.name);
      await expectScreen(page, 'Map', mode);
      await picture('empty');
    });

    const [north, south, west] = [
      newOldPractice(`Bettong ${label} Practice`, 'Nowra'),
      newOldPractice(`Bettong ${label} Practice`, 'Dubbo'),
      newOldPractice(`Currawong ${label} Family Practice`, 'Orange'),
    ];
    const longName = `Maximiliana ${'Invented-Longname '.repeat(11)}`.slice(0, 199).trim() + 'x';
    const all = STATUSES.map(([status, words, place], index) => {
      const patient = index === 3 ? longName : `Pat ${String(index)} ${label}`;
      const entry = index % 3 === 0 ? north : index % 3 === 1 ? south : west;
      return {
        ...newRequest(practice, staff, entry, patient, status),
        entry,
        patient,
        words,
        // Its last parts, so that no name can stand for a status.
        last: TO_PHONE.includes(status) ? [words, 'Needs you'] : [words],
        place,
      };
    });
    const twins = [1, 2].map(() => newRequest(practice, staff, west, `Twin ${label}`, 'OPENED'));
    newRequest(practice, staff, west, `Finished ${label}`, 'COMPLETE');

    await test.step('every status has its place', async () => {
      await page.reload();
      await expect(boats(page)).toHaveCount(12);
      for (const { id, entry, patient, last, place } of all) {
        await expect(boat(page, id)).toHaveAttribute('data-place', place);
        await expectEndsWith(page, id, last);
        // The whole of a long name, too.
        await expect(boat(page, id).getByRole('link')).toHaveAccessibleName(
          new RegExp(
            `^${patient} ?, ${entry === west ? `Currawong ${label} Family Practice` : `Bettong ${label} Practice, ${entry === north ? 'Nowra' : 'Dubbo'}`} ?, ${last.join(' ?, ')}$`,
          ),
        );
      }
      const nearest = await placesOf(page);
      for (const { id, entry, place } of all) {
        const { island, side } = nearest[id] ?? {};
        expect([id, side]).toEqual([id, place]);
        if (place === 'there' || place === 'between') {
          expect([id, island]).toEqual([id, `island-${entry}`]);
        }
      }
      await expect(page.getByRole('main')).not.toContainText(`Finished ${label}`);
      for (const { reference, id } of twins) {
        await expect(boat(page, id)).toContainText(reference);
      }
      await expect(page.locator(`#island-${north}`)).toContainText('Nowra');
      await expect(page.locator(`#island-${south}`)).toContainText('Dubbo');
      await expect(page.locator(`#island-${west}`)).not.toContainText('Orange');
      await expectScreen(page, 'Map', mode);
      await picture('all');
    });

    await test.step('nothing covers anything, also at the smallest width', async () => {
      for (const width of [1920, 1366, 1024, 900]) {
        await page.setViewportSize({ width, height: 768 });
        await expect(boats(page)).toHaveCount(12);
        await expectNothingCovered(page);
      }
      await expectAccessible(page);
      await picture('900');
      await page.setViewportSize({ width: 1366, height: 768 });
      const lines = await boat(page, all[3]?.id ?? '')
        .getByText(longName)
        .evaluate((one) => one.clientHeight / Number.parseFloat(getComputedStyle(one).lineHeight));
      expect(Math.round(lines)).toBe(2);
    });

    await test.step('nothing about a patient is kept or in an address', async () => {
      expect(page.url()).toBe(`${STAFF}/map`);
      expect(await page.title()).toBe('Map - FilesAcross');
      const stored = await page.evaluate(() =>
        JSON.stringify([
          Object.entries(localStorage),
          Object.entries(sessionStorage),
          history.state,
        ]),
      );
      expect(stored).not.toContain(label);
      expect(stored).not.toContain('Maximiliana');
    });

    await test.step('the list has the same ones', async () => {
      // The status itself, because a name could have the same words.
      for (const { id, last } of all) {
        await expectEndsWith(page, id, last);
      }
      const onMap = await boats(page).evaluateAll((found) =>
        found.map((one) => one.dataset.boat ?? ''),
      );
      const ids = [...all, ...twins].map(({ id }) => id).sort();
      expect(onMap.sort()).toEqual(ids);
      await link(page, 'All requests').press('Enter');
      // The boats of the Map have it too, until the list is there.
      const rows = page.locator('[data-request]:not([data-boat])');
      await expect(rows).toHaveCount(12);
      const inList = await rows.evaluateAll((found) =>
        found.map((one) => one.dataset.request ?? ''),
      );
      expect(inList.sort()).toEqual(ids);
      for (const { id, words } of all) {
        const status = page
          .locator(`[data-request="${id}"] dl > div`)
          .filter({ has: page.getByText('Status', { exact: true }) });
        // Without what follows it, such as an email that wasn't sent.
        const text = await status.locator('dd').evaluate((one) => one.firstChild?.textContent);
        expect([id, text]).toEqual([id, words]);
      }
    });

    await test.step('hidden names stay hidden in both, until it is pressed again', async () => {
      await button(page, 'Hide names').press('Enter');
      const main = page.getByRole('main');
      await expect(main).not.toContainText('Pat ');
      await expect(link(page, all[0]?.reference ?? '')).toBeVisible();
      await expectScreen(page, 'All requests', mode);
      await page.goto(`${STAFF}/map`);
      await expect(boats(page)).toHaveCount(12);
      await expect(main).not.toContainText('Pat ');
      await expect(main).not.toContainText('Maximiliana');
      await expect(button(page, 'Hide names')).toHaveAttribute('aria-pressed', 'true');
      await expectScreen(page, 'Map', mode);
      await picture('hidden');
      // Beside the Map, nothing says whose it is until somebody asks.
      const [first] = all;
      await boat(page, first?.id ?? '')
        .getByRole('link')
        .press('Enter');
      await expect(panelOf(page)).toContainText('Waiting for signature');
      await expect(page.locator('body')).not.toContainText('Pat ');
      await expect(page.locator('body')).not.toContainText('23 April 1961');
      await expect(panelOf(page).getByRole('heading', { name: 'Notes' })).toHaveCount(0);
      await expectScreen(page, 'Map', mode);
      await picture('hidden panel');
      await button(page, 'Show details').press('Enter');
      await expect(panelOf(page)).toContainText(first?.patient ?? '?');
      await expect(panelOf(page)).toContainText('23 April 1961');
      await button(page, 'Show details').press('Enter');
      await expect(panelOf(page).getByText(first?.patient ?? '?')).toBeHidden();
      await expect(panelOf(page).getByRole('heading', { name: 'Notes' })).toHaveCount(0);
      // Whoever opens its own page wants to see whose it is.
      await link(page, 'Open its own page').press('Enter');
      await expectHeading(page, 'Request');
      await expect(main).toContainText(first?.patient ?? '?');
      await expect(main).toContainText('23 April 1961');
      await link(page, 'Map').press('Enter');
      await expect(boats(page)).toHaveCount(12);
      await expect(panelOf(page)).toContainText(first?.reference ?? '?');
      await expect(main).not.toContainText('Pat ');
      await button(page, 'Close').press('Enter');
      await expect(panelOf(page)).toHaveCount(0);
    });

    await test.step('without room for the Map there is the list', async () => {
      // 1366 and 1280 pixels at 200%, and the smallest that WCAG asks for.
      for (const width of [683, 640, 320]) {
        await page.setViewportSize({ width, height: 700 });
        await expect(page.getByText(NARROW)).toBeVisible();
        await expect(page.locator(MAP)).toHaveCount(0);
        await expect(link(page, all[0]?.reference ?? '')).toBeVisible();
        const [inner, whole] = await page.evaluate(() => [
          window.innerWidth,
          document.documentElement.scrollWidth,
        ]);
        expect(whole).toBeLessThanOrEqual(inner);
        await expectScreen(page, 'Map', mode);
      }
      await picture('narrow');
      await page.setViewportSize({ width: 1366, height: 768 });
      await expect(boats(page)).toHaveCount(12);
      await expect(page.getByRole('main')).not.toContainText('Pat ');
      await button(page, 'Hide names').press('Enter');
      await expect(page.getByRole('main')).toContainText('Pat ');
    });

    await test.step('a keyboard is enough, and nothing can be dragged', async () => {
      const skip = link(page, 'Skip the Map');
      await skip.focus();
      await expect(skip).toBeInViewport();
      await skip.press('Enter');
      await expect(page.getByText('End of the Map')).toBeFocused();
      const last = boat(page, all[8]?.id ?? '').getByRole('link');
      expect(await last.evaluate((one: HTMLElement) => one.draggable)).toBe(false);
      await last.focus();
      await expect(last).toBeInViewport();
      await picture('focus');
      await last.press('Enter');
      await expect(panelOf(page).getByRole('heading').first()).toBeFocused();
      expect(page.url()).toBe(`${STAFF}/map/${all[8]?.id ?? ''}`);
      await expect(boats(page)).toHaveCount(12);
      await page.keyboard.press('Escape');
      await expect(last).toBeFocused();
      expect(page.url()).toBe(`${STAFF}/map`);
    });

    const opened = all[4];
    const openedLink = boat(page, opened?.id ?? '').getByRole('link');

    await test.step('a Request opens beside the Map, which stays where it was', async () => {
      await openedLink.focus();
      const order = await islandsOf(page);
      const before = await openedLink.boundingBox();
      await openedLink.press('Enter');
      await expect(panelOf(page)).toContainText(opened?.patient ?? '?');
      await expect(openedLink).toHaveAttribute('aria-current', 'true');
      const during = await openedLink.boundingBox();
      expect(Math.abs((during?.y ?? 0) - (before?.y ?? 0))).toBeLessThanOrEqual(2);
      expect(await islandsOf(page)).toEqual(order);
      await expectScreen(page, 'Map', mode);
      await picture('panel');
      for (const width of [1920, 1366, 1024, 900]) {
        await page.setViewportSize({ width, height: 768 });
        await expect(boats(page)).toHaveCount(12);
        await expectNothingCovered(page);
        await expectBeside(page);
        await expect(openedLink).toBeInViewport();
      }
      await expectAccessible(page);
      await picture('panel 900');
      await page.setViewportSize({ width: 1366, height: 768 });
    });

    await test.step('in a narrow window it is alone, and nothing typed is lost', async () => {
      const note = field(page, 'New note');
      await note.fill(secret(`Typed ${label}`));
      for (const width of [683, 320]) {
        await page.setViewportSize({ width, height: 700 });
        await expect(page.locator(MAP)).toHaveCount(0);
        await expect(note).toHaveValue(`Typed ${label}`);
        await expect(page.getByText(NARROW)).toHaveCount(0);
        const [inner, whole] = await page.evaluate(() => [
          window.innerWidth,
          document.documentElement.scrollWidth,
        ]);
        expect(whole).toBeLessThanOrEqual(inner);
        await expectScreen(page, 'Map', mode);
      }
      await picture('panel narrow');
      await page.setViewportSize({ width: 1366, height: 768 });
      await expect(boats(page)).toHaveCount(12);
      await expect(note).toHaveValue(`Typed ${label}`);
      await button(page, 'Close').press('Enter');
      await expect(openedLink).toBeFocused();
    });

    await test.step('an island has every open Request to it', async () => {
      const island = page.locator(`#island-${north}`);
      await expect(island).toHaveAccessibleName(
        new RegExp(`^Bettong ${label} Practice ?, ?Nowra ?, 4 open Requests$`),
      );
      await island.press('Enter');
      await expect(panelOf(page).getByRole('listitem')).toHaveCount(4);
      await expect(link(page, 'Request records from this practice')).toBeVisible();
      await expectScreen(page, 'Map', mode);
      await picture('island');
      for (const width of [1366, 1024, 900]) {
        await page.setViewportSize({ width, height: 768 });
        await expectNothingCovered(page);
        await expectBeside(page);
      }
      // In a narrow window there is the list, and the island is there again with the Map.
      await page.setViewportSize({ width: 683, height: 700 });
      await expect(page.getByText(NARROW)).toBeVisible();
      await expect(panelOf(page)).toHaveCount(0);
      await page.setViewportSize({ width: 1366, height: 768 });
      await expect(panelOf(page).getByRole('listitem')).toHaveCount(4);
      await panelOf(page)
        .getByRole('listitem')
        .getByRole('link', { name: new RegExp(`^${all[6]?.patient ?? '?'},`) })
        .press('Enter');
      await expect(panelOf(page)).toContainText(all[6]?.reference ?? '?');
      expect(page.url()).toBe(`${STAFF}/map/${all[6]?.id ?? ''}`);
      await page.keyboard.press('Escape');
      await expect(boat(page, all[6]?.id ?? '').getByRole('link')).toBeFocused();
      await openedLink.press('Enter');
      await expect(panelOf(page)).toContainText(opened?.patient ?? '?');
    });

    await test.step('what is not saved, and what failed when nobody looked', async () => {
      await button(page, 'Close it for another reason').press('Enter');
      await page.getByRole('combobox', { name: 'Reason' }).selectOption('OTHER');
      await field(page, 'What is the reason?').fill(secret(`Typed reason ${label}`));
      await page.keyboard.press('Escape');
      await expect(panelOf(page)).toContainText("What you typed isn't saved.");
      await expect(panelOf(page).getByRole('heading').first()).toBeFocused();
      await expectScreen(page, 'Map', mode);
      await picture('unsaved');
      let answer: () => void = () => undefined;
      const isAnswered = new Promise<void>((resolve) => {
        answer = resolve;
      });
      await page.route('**/requests/*/close', async (route) => {
        await isAnswered;
        await route.fulfill({
          ...{ status: 409, contentType: 'application/problem+json' },
          body: JSON.stringify({ type: 'about:blank', status: 409, code: 'request-changed' }),
        });
      });
      const isAsked = page.waitForRequest('**/requests/*/close');
      await button(page, 'Close this Request').press('Enter');
      await isAsked;
      await boat(page, all[6]?.id ?? '')
        .getByRole('link')
        .press('Enter');
      await expect(panelOf(page)).toContainText(all[6]?.reference ?? '?');
      answer();
      const failure = link(
        page,
        `The last action for ${opened?.reference ?? ''} didn't work. Open it to see how it stands.`,
      );
      await expect(failure).toBeVisible();
      await expectScreen(page, 'Map', mode);
      await picture('failed');
      await page.unroute('**/requests/*/close');
      await failure.press('Enter');
      await expect(panelOf(page)).toContainText(opened?.patient ?? '?');
      await expect(failure).toHaveCount(0);
    });

    /** With more contrast, with the colours of the system, and in every palette. */
    const expectSeen = async (what: string) => {
      await page.emulateMedia({ contrast: 'more' });
      await expectAccessible(page);
      const edge = await boat(page, all[0]?.id ?? '')
        .locator('svg + span')
        .evaluate((one) => {
          const { borderColor, color } = getComputedStyle(one);
          return borderColor === color;
        });
      expect(edge).toBe(true);
      await picture(`contrast ${what}`);
      await page.emulateMedia({ contrast: null, forcedColors: 'active' });
      await picture(`forced ${what}`);
      await page.emulateMedia({ forcedColors: null });
      for (const palette of PALETTES) {
        await page.evaluate((name) => {
          document.documentElement.dataset.palette = name;
        }, palette);
        await expectReadable(page);
      }
    };

    await test.step('every palette and contrast can be read beside a Request', async () => {
      await expectSeen('request');
    });

    await test.step('and beside an island, and on the Map alone', async () => {
      await page.locator(`#island-${north}`).press('Enter');
      await expect(panelOf(page).getByRole('listitem')).toHaveCount(4);
      await expectSeen('island');
      await button(page, 'Close').press('Enter');
      await expect(panelOf(page)).toHaveCount(0);
      await expectSeen('alone');
    });

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** MOVES and NO_SERVER. */
for (const motion of ['no-preference', 'reduce'] as const) {
  test(`a boat goes to its new place by itself (${motion})`, async ({ browser }, { project }) => {
    test.setTimeout(150_000);
    const label = `${project.name} ${motion}`;
    const { context, page, mistakes } = await open(browser, 'light', {
      ...{ viewport: { width: 1366, height: 768 }, reducedMotion: motion },
    });
    const practice = newPractice(`Moving ${label} Clinic`);
    const staff = newPerson(practice, `Tansy ${label}`, 'STAFF');
    await signInAs(context, staff);
    const entry = newOldPractice(`Dingo ${label} Practice`, 'Dubbo');
    const [moving, still] = [
      newRequest(practice, staff, entry, `Moving ${label}`, 'OPENED').id,
      newRequest(practice, staff, entry, `Still ${label}`, 'OPENED').id,
    ];
    await noteMoves(page);
    await page.goto(`${STAFF}/map`);
    await expect(boats(page)).toHaveCount(2);
    const island = await page.locator(`#island-${entry}`).boundingBox();
    await boat(page, moving).getByRole('link').focus();

    setStatus(moving, 'BEING_CHECKED');
    // 15 seconds, and some more for a computer that is busy.
    await expect(boat(page, moving)).toHaveAttribute('data-place', 'between', { timeout: 20_000 });
    await expect(boat(page, moving).getByRole('link')).toBeFocused();
    await expect(page.getByText(`Changed: Moving ${label}, Dingo`)).toBeAttached();
    expect(await movesOf(page)).toEqual(motion === 'reduce' ? [] : [moving]);
    await expect(boat(page, still)).toHaveAttribute('data-place', 'there');
    const after = await page.locator(`#island-${entry}`).boundingBox();
    expect(after?.x).toBe(island?.x);

    await page.route('**/requests/open/mark', (route) => route.abort());
    await expect(page.getByText(OLD)).toBeVisible({ timeout: 20_000 });
    await expect(boats(page)).toHaveCount(2);
    await expectAccessible(page);
    setStatus(moving, 'RECEIVED');
    await page.unroute('**/requests/open/mark');
    // Nothing changes by itself any more, until somebody asks.
    await button(page, 'Stop updating by itself').press('Enter');
    await expect(button(page, 'Stop updating by itself')).toHaveAttribute('aria-pressed', 'true');
    await expect(boat(page, moving)).toHaveAttribute('data-place', 'between');
    await expectAccessible(page);
    await button(page, 'Check now').press('Enter');
    await expect(page.getByText(OLD)).toHaveCount(0);
    await expect(boat(page, moving)).toHaveAttribute('data-place', 'arrived');

    // The list notices it as well.
    await link(page, 'All requests').press('Enter');
    await expect(page.getByRole('listitem')).toHaveCount(2);
    setStatus(still, 'REFUSED');
    await expect(page.getByRole('listitem').filter({ hasText: `Still ${label}` })).toContainText(
      'Refused',
      { timeout: 20_000 },
    );

    expect(mistakes).toEqual([]);
    await context.close();
  });
}

/** VIEWED and DROP. */
test('one opening counts once, and nothing can be dropped', async ({ browser }, { project }) => {
  test.setTimeout(150_000);
  const label = project.name;
  const { context, page, mistakes } = await open(browser, 'light', {
    viewport: { width: 1366, height: 768 },
  });
  const practice = newPractice(`Counted ${label} Clinic`);
  const admin = newPerson(practice, `Iris ${label}`, 'PRACTICE_ADMIN');
  checkCompletely(practice, admin);
  await signInAs(context, admin);
  const entry = newOldPractice(`Potoroo ${label} Practice`, 'Dubbo');
  const { id } = newRequest(practice, admin, entry, `Counted ${label}`, 'SENT');
  await page.goto(`${STAFF}/map`);
  const panel = panelOf(page);
  const it = boat(page, id).getByRole('link');
  const isLoadedAgain = () =>
    page.waitForResponse((answer) =>
      new URL(answer.url()).pathname.endsWith(`/requests/${id}/open`),
    );

  await it.press('Enter');
  await expect(panel).toContainText(`Counted ${label}`);
  await button(page, 'Stop updating by itself').press('Enter');
  for (const [status, words] of [
    ['OPENED', 'Opened'],
    ['BEING_CHECKED', 'Being checked'],
  ] as const) {
    setStatus(id, status);
    const again = isLoadedAgain();
    await button(page, 'Check now').press('Enter');
    await again;
    await expect(panel.getByText(words, { exact: true })).toBeVisible();
  }
  await button(page, 'Show who opened this Request').press('Enter');
  const views = panel.getByRole('listitem').filter({ hasText: new RegExp(`^Iris ${label}, `) });
  await expect(views).toHaveCount(1);
  // Its own page is the same opening.
  await link(page, 'Open its own page').press('Enter');
  await expectHeading(page, 'Request');
  await button(page, 'Show who opened this Request').press('Enter');
  const onPage = page.getByRole('listitem').filter({ hasText: new RegExp(`^Iris ${label}, `) });
  await expect(onPage).toHaveCount(1);
  await link(page, 'Map').press('Enter');
  await button(page, 'Close').press('Enter');
  await expect(panel).toHaveCount(0);
  await it.press('Enter');
  await button(page, 'Show who opened this Request').press('Enter');
  await expect(views).toHaveCount(2);

  const note = field(page, 'New note');
  await note.fill(secret(`Half a note, ${label}`));
  for (const target of [it, page.locator(`#island-${entry}`), note, page.locator('body')]) {
    for (const what of ['file', 'link'] as const) {
      const isRefused = await target.evaluate((element, kind) => {
        const data = new DataTransfer();
        if (kind === 'file') {
          data.items.add(new File(['invented'], 'invented.pdf', { type: 'application/pdf' }));
        } else {
          data.setData('text/uri-list', 'https://dropped.example/');
          data.setData('text/plain', 'https://dropped.example/');
        }
        return ['dragover', 'drop'].map((type) => {
          const event = new DragEvent(type, {
            ...{ bubbles: true, cancelable: true, dataTransfer: data },
          });
          element.dispatchEvent(event);
          return event.defaultPrevented;
        });
      }, what);
      expect(isRefused).toEqual([true, true]);
    }
  }
  expect(page.url()).toBe(`${STAFF}/map/${id}`);
  await expect(note).toHaveValue(`Half a note, ${label}`);
  await expect(boat(page, id)).toHaveAttribute('data-place', 'between');

  expect(mistakes).toEqual([]);
  await context.close();
});

/** LONG_STEP, KEYBOARD, and "the Map stays where it was". */
test('the Map stays where it is, whatever opens beside it', async ({ browser }, { project }) => {
  test.setTimeout(150_000);
  const label = project.name;
  const { context, page, mistakes } = await open(browser, 'light', {
    viewport: { width: 1366, height: 768 },
  });
  const practice = newPractice(`Placed ${label} Clinic`);
  const staff = newPerson(practice, `Mulga ${label}`, 'STAFF');
  await signInAs(context, staff);
  // By name: the first is on the left, the second on the right.
  const [left, right] = [
    newOldPractice(`Brolga ${label} Practice`, 'Dubbo'),
    newOldPractice(`Dunnart ${label} Practice`, 'Orange'),
  ];
  const add = (entry: string, patient: string, status: string) =>
    newRequest(practice, staff, entry, `${patient} ${label}`, status).id;
  const waiting = add(left, 'Placed one', 'WAITING_FOR_SIGNATURE');
  const arrived = add(right, 'Placed two', 'RECEIVED');
  const [sent, checked] = [
    add(left, 'Placed three', 'SENT'),
    add(left, 'Placed four', 'BEING_CHECKED'),
  ];
  const far = add(right, 'Placed five', 'OPENED');
  const on = (id: string) => boat(page, id).getByRole('link');
  const panel = panelOf(page);

  await test.step('"Back" leads to the same panel, and then away from the Map', async () => {
    await page.goto(STAFF);
    await link(page, 'Map').press('Enter');
    await expect(boats(page)).toHaveCount(5);
    await on(far).press('Enter');
    await expect(panel).toContainText(`Placed five ${label}`);
    await on(waiting).press('Enter');
    await expect(panel).toContainText(`Placed one ${label}`);
    const order = await islandsOf(page);
    await link(page, 'Open the form of this Request').press('Enter');
    await expectHeading(page, 'Request details');
    await page.goBack();
    await expect(panel).toContainText(`Placed one ${label}`);
    expect(await islandsOf(page)).toEqual(order);
    await page.goBack();
    await expectHeading(page, 'Home');
  });

  await test.step('Tab goes from place to place', async () => {
    await page.goto(`${STAFF}/map`);
    await expect(boats(page)).toHaveCount(5);
    await on(waiting).focus();
    const expected = [arrived, `island-${left}`, sent, checked, `island-${right}`, far];
    const found: string[] = [];
    // On a Mac, Safari leaves out links with Tab alone, as its users know it.
    const isSafari = project.name === 'webkit' && process.platform === 'darwin';
    while (found.length < expected.length) {
      await page.keyboard.press(isSafari ? 'Alt+Tab' : 'Tab');
      found.push(
        await page.evaluate(() => {
          const now = document.activeElement;
          return now?.closest<HTMLElement>('[data-boat]')?.dataset.boat ?? now?.id ?? '';
        }),
      );
    }
    expect(found).toEqual(expected);
  });

  /** From the top of the window. */
  const heights = async (...ids: string[]) => {
    const tops = [];
    for (const id of ids) {
      tops.push((await on(id).boundingBox())?.y ?? 0);
    }
    tops.push((await page.locator(`#island-${left}`).boundingBox())?.y ?? 0);
    return tops;
  };
  /** The Map gets lower beside a panel, so an island can be somewhere else than without one. */
  const expectSame = async (before: number[], ...ids: string[]) => {
    await expect(async () => {
      const now = await heights(...ids);
      const moved = before.map((top, index) => Math.abs(top - (now[index] ?? 0)));
      expect(Math.max(...moved)).toBeLessThanOrEqual(2);
    }).toPass({ timeout: 5000 });
  };

  await test.step('nothing moves in the window, when it closes and after an action', async () => {
    // Four boats at the own practice need two rows, and four beside a panel: all others move down.
    for (const patient of ['Placed six', 'Placed seven', 'Placed eight']) {
      add(left, patient, 'WAITING_FOR_SIGNATURE');
    }
    await page.reload();
    await expect(boats(page)).toHaveCount(8);
    const tall = async () => (await page.locator('#map-of-requests').boundingBox())?.height ?? 0;
    const low = await tall();
    await on(sent).focus();
    const alone = await heights(sent);
    await on(sent).press('Enter');
    await expect(panel).toContainText(`Placed three ${label}`);
    expect(await tall()).toBeGreaterThan(low + 50);
    await expectSame(alone.slice(0, 1), sent);
    const beside = await heights(sent);
    await field(page, 'New note').fill(secret(`Placed note ${label}`));
    // The field moved the panel, and never the Map.
    await expectSame(beside, sent);
    await button(page, 'Save the note').press('Enter');
    await expect(panel.getByText('The note is saved.')).toBeVisible();
    await expectSame(beside, sent);
    await page.keyboard.press('Escape');
    await expect(panel).toHaveCount(0);
    await expect(on(sent)).toBeFocused();
    await expectSame(alone.slice(0, 1), sent);
  });

  await test.step('a boat on the right is seen, however narrow the Map gets', async () => {
    await on(far).press('Enter');
    await expect(panel).toContainText(`Placed five ${label}`);
    await page.setViewportSize({ width: 900, height: 768 });
    await expect(on(far)).toBeInViewport({ ratio: 0.9 });
    await button(page, 'Close').press('Enter');
    await expect(panel).toHaveCount(0);
    await on(far).press('Enter');
    await expect(panel).toContainText(`Placed five ${label}`);
    await expect(on(far)).toBeInViewport({ ratio: 0.9 });
    await button(page, 'Close').press('Enter');
    await page.setViewportSize({ width: 1366, height: 768 });
  });

  await test.step('nothing can be dragged', async () => {
    await expect(panel).toHaveCount(0);
    await on(sent).scrollIntoViewIfNeeded();
    const [from, to] = [
      await on(sent).boundingBox(),
      await page.locator('#own-island').boundingBox(),
    ];
    /** From the own island, because a browser may move the page under the mouse. */
    const places = async () => {
      const own = await page.locator('#own-island').boundingBox();
      const all = [];
      for (const id of [sent, checked, far]) {
        const box = await on(id).boundingBox();
        all.push(Math.round((box?.x ?? 0) - (own?.x ?? 0)));
        all.push(Math.round((box?.y ?? 0) - (own?.y ?? 0)));
      }
      return all;
    };
    const before = await places();
    const middle = (box: typeof from) =>
      [(box?.x ?? 0) + (box?.width ?? 0) / 2, (box?.y ?? 0) + (box?.height ?? 0) / 2] as const;
    await page.mouse.move(...middle(from));
    await page.mouse.down();
    await page.mouse.move(...middle(to), { steps: 12 });
    await page.mouse.up();
    // Firefox opens a link that was pressed, wherever the mouse is let go.
    expect(await places()).toEqual(before);
    await expect(boat(page, sent)).toHaveAttribute('data-place', 'there');
    await expect(panel).toHaveCount(0);
    expect(page.url()).toBe(`${STAFF}/map`);
  });

  expect(mistakes).toEqual([]);
  await context.close();
});
