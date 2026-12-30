/** The Map with every open Request as a boat, beside the list of the same ones (Story 8.2). */
import { expect, test, type Page } from '@playwright/test';
import { randomInt, randomUUID } from 'node:crypto';
import { mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { PALETTES } from '../ui-tokens/src/palettes';
import { expectAccessible, setting } from './apps';
import { expectReadable } from './contrast';
import { newPerson, newPractice, signInAs, type Person, type Practice } from './people';
import { button, expectScreen, link, MODES, open } from './screens';
import { expectHeading, inDatabase, secret, STAFF } from './steps';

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
    test.setTimeout(240_000);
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
        place,
      };
    });
    const twins = [1, 2].map(() => newRequest(practice, staff, west, `Twin ${label}`, 'OPENED'));
    newRequest(practice, staff, west, `Finished ${label}`, 'COMPLETE');

    await test.step('every status has its place', async () => {
      await page.reload();
      await expect(boats(page)).toHaveCount(12);
      for (const { id, patient, words, place } of all) {
        await expect(boat(page, id)).toHaveAttribute('data-place', place);
        // Its last part, so that no name can stand for a status.
        await expect(boat(page, id).locator('a > span > span').last()).toHaveText(words);
        // The whole of a long name, too.
        await expect(boat(page, id).getByRole('link')).toHaveAccessibleName(
          new RegExp(`^${patient} ?, `),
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
      for (const { id, words } of all) {
        await expect(boat(page, id).locator('a > span > span').last()).toHaveText(words);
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
      // Whoever opens one wants to see whose it is.
      const [first] = all;
      await boat(page, first?.id ?? '')
        .getByRole('link')
        .press('Enter');
      await expectHeading(page, 'Request');
      await expect(main).toContainText(first?.patient ?? '?');
      await expect(main).toContainText('23 April 1961');
      await link(page, 'Map').press('Enter');
      await expect(boats(page)).toHaveCount(12);
      await expect(main).not.toContainText('Pat ');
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
      await expectHeading(page, 'Request');
      expect(page.url()).toBe(`${STAFF}/requests/${all[8]?.id ?? ''}`);
      await link(page, 'Map').press('Enter');
      await expect(boats(page)).toHaveCount(12);
    });

    await test.step('more contrast, and the colours of the system', async () => {
      await page.emulateMedia({ contrast: 'more' });
      await expectAccessible(page);
      const edge = await boat(page, all[0]?.id ?? '')
        .locator('svg + span')
        .evaluate((one) => {
          const { borderColor, color } = getComputedStyle(one);
          return borderColor === color;
        });
      expect(edge).toBe(true);
      await picture('contrast');
      await page.emulateMedia({ contrast: null, forcedColors: 'active' });
      await picture('forced');
      await page.emulateMedia({ forcedColors: null });
    });

    await test.step('every palette can be read', async () => {
      for (const palette of PALETTES) {
        await page.evaluate((name) => {
          document.documentElement.dataset.palette = name;
        }, palette);
        await expectReadable(page);
      }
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
