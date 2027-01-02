import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter, MemoryRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { RequestMap } from './features/map/RequestMap';
import { RequestList } from './features/requests/RequestList';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import { waiting } from './testing/inventedRequests';

/** The Map, "Hide names", and how both views notice a change (Story 8.2). */

const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
const P = `practices/${PRACTICE}`;
const ALL = `GET ${P}/requests/open`;
const MARK = `GET ${P}/requests/open/mark`;
const LIST = `POST ${P}/requests/list`;
const OPEN = `POST ${P}/requests/one/open`;
const OLD = words.requests.old;

const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
const unreachable = () => Promise.reject(new TypeError('failed'));
const OURS = nameOfPalette(LAVENDER);
const session =
  (more: object = {}) =>
  () =>
    Response.json({
      ...{ role: 'STAFF', state: 'SIGNED_IN', practice: PRACTICE, email: 'kim@clinic.example' },
      ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
      ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, suspended: false, helpEnded: false },
      ...{ newRequestsStopped: false, timeZone: 'Australia/Sydney' },
      ...more,
    });
const harbour = { id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' };
const one = (more: object = {}) => ({
  ...{ id: 'one', reference: '7KQ-4TX', patient: 'Zoë Invented', oldPractice: harbour },
  ...{ status: 'SENT', aboutToLeave: false, locked: false, onHold: false },
  needsAction: false,
  ...more,
});
const now = (mark: string, askAgainSeconds = 15) => ({ mark, askAgainSeconds });
const map =
  (mark: string, ...requests: object[]) =>
  () =>
    Response.json({ requests, now: now(mark) });
const mark = (value: string) => () => Response.json(now(value));
const row = (more: object = {}) => ({ ...one(more), since: '2026-12-20T13:30:00Z', days: 4 });
const list =
  (value: string, ...requests: object[]) =>
  () =>
    Response.json({ requests: requests.map(row), next: null, now: now(value) });

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, (request: Request) => Response | Promise<Response>>;
let asked: string[];
let width: number;
/** The size of the letters that the browser is set to. */
let letters: number;
let hasLessMotion: boolean;
let widths: Set<() => void>;
const animate = vi.fn<(...options: unknown[]) => { playState: string; cancel: () => void }>();
/** Whoever wants less motion can say so at any time. */
let motions: Set<() => void>;

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const times = (what: string) => asked.filter((found) => found === what).length;
const main = () => screen.getByRole('main').textContent;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const boats = () =>
  screen
    .queryAllByRole('link')
    .filter((link) => link.closest('[data-boat]'))
    .map((link) => link.textContent);
const placeOf = (name: RegExp) =>
  screen.getByRole('link', { name }).closest('[data-boat]')?.getAttribute('data-place');
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function open(address: string) {
  window.history.replaceState(null, '', address);
  render(
    <StrictMode>
      <PrimeReactProvider value={PRIMEREACT}>
        <BrowserRouter>
          <App />
        </BrowserRouter>
      </PrimeReactProvider>
    </StrictMode>,
  );
  await pass(0);
}
async function resizeTo(pixels: number) {
  width = pixels;
  await act(async () => {
    for (const changed of widths) {
      changed();
    }
    await vi.advanceTimersByTimeAsync(0);
  });
}
/** Another tab is in front, or this one again. */
async function show(state: 'hidden' | 'visible') {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
  fireEvent(document, new Event('visibilitychange'));
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  // Of an earlier test.
  forgetMap();
  asked = [];
  width = 1366;
  letters = 16;
  hasLessMotion = false;
  widths = new Set();
  motions = new Set();
  animate.mockReset().mockImplementation(() => ({ playState: 'running', cancel: vi.fn() }));
  vi.stubGlobal('matchMedia', (query: string) => ({
    get matches() {
      return query.includes('reduced-motion')
        ? hasLessMotion
        : width >= Number(/\(min-width: ([\d.]+)em\)/.exec(query)?.[1]) * letters;
    },
    addEventListener: (_: string, changed: () => void) =>
      (query.includes('reduced-motion') ? motions : widths).add(changed),
    removeEventListener: (_: string, changed: () => void) =>
      (query.includes('reduced-motion') ? motions : widths).delete(changed),
  }));
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe = vi.fn();
      disconnect = vi.fn();
    },
  );
  Element.prototype.animate = animate as never;
  answers = {
    'GET session': session(),
    [`GET ${P}`]: () =>
      Response.json({
        name: 'Invented Clinic',
        check: { version: 1, checked: true, stopped: false, changed: [] },
      }),
    [ALL]: map('m1', one()),
    [MARK]: mark('m1'),
    [LIST]: list('m1', {}),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    asked.push(what);
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer(request);
  });
});

afterEach(() => {
  // A choice that couldn't be kept ends, as with another page.
  act(() => {
    window.dispatchEvent(new StorageEvent('storage', { key: null }));
  });
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('the Map', () => {
  it('has the own practice first, then each island with its boats', async () => {
    answers[ALL] = map(
      'm1',
      one({ id: '1', patient: 'Ana', status: 'READY_TO_SEND', aboutToLeave: true }),
      one({ id: '2', patient: 'Ben', status: 'CANNOT_UPLOAD', locked: true, onHold: true }),
      one({ id: '3', patient: 'Cem', status: 'BEING_CHECKED' }),
      one({ id: '4', patient: 'Dan', status: 'RECEIVED', needsAction: true }),
    );
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Map' }));
    await pass(0);

    expect(heading()).toBe('Map');
    const islands = [...within(screen.getByRole('list', { name: 'Map' })).getAllByRole('listitem')]
      .filter((item) => !item.hasAttribute('data-boat'))
      .map((item) => item.textContent);
    expect(islands).toHaveLength(2);
    expect(islands[0]).toContain('Invented Clinic');
    expect(islands[1]).toContain('Harbour Medical');
    expect(boats()).toEqual([
      'Ana, Harbour Medical, Ready to send, About to be sent',
      'Dan, Harbour Medical, Received, Needs you',
      "Ben, Harbour Medical, Can't upload, The link is locked, On hold",
      'Cem, Harbour Medical, Being checked',
    ]);
    expect(screen.getByRole('list', { name: 'At Harbour Medical' }).textContent).toContain('Ben');
    const link = screen.getByRole('link', { name: /^Dan/ });
    expect(link.getAttribute('href')).toBe('/map/4');
    expect(link.getAttribute('draggable')).toBe('false');
    // Neither the address nor the title or the storage of the browser says who it is.
    expect(document.title).toBe('Map - FilesAcross');
    expect(window.location.pathname).toBe('/map');
    expect(
      JSON.stringify([Object.entries(localStorage), Object.entries(sessionStorage)]),
    ).not.toMatch(/Ana|Ben|Cem|Dan|Harbour/);
  });

  it('explains how to start when nothing is open', async () => {
    answers[ALL] = map('m1');
    await open('/map');
    expect(main()).toContain(words.map.empty);
    expect(main()).toContain('Invented Clinic');
    expect(boats()).toEqual([]);
    expect(screen.getByRole('link', { name: 'Request records' })).toBeTruthy();
  });

  it('jumps past the boats without changing the address', async () => {
    await open('/map');
    fireEvent.click(screen.getByRole('link', { name: 'Skip the Map' }));
    expect(document.activeElement?.textContent).toBe('End of the Map');
    expect(window.location.hash).toBe('');
  });

  it('is not for the Super Admin', async () => {
    answers['GET session'] = session({ role: 'SUPER_ADMIN', practice: undefined });
    await open('/map');
    expect(heading()).toBe('Home');
    expect(times(ALL)).toBe(0);
    expect(screen.queryByRole('link', { name: 'Map' })).toBeNull();
  });

  it('reads the whole of a long name', async () => {
    const name = 'Maximiliana '.repeat(17).trim();
    answers[ALL] = map('m1', one({ patient: name }));
    await open('/map');
    expect(boats()).toEqual([`${name}, Harbour Medical, Sent`]);
  });
});

describe('a change while the Map is open', () => {
  /** jsdom draws nothing, so each place is somewhere else. */
  const drawPlaces = () => {
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: Element,
    ) {
      const x = this.getAttribute('data-place') === 'there' ? 100 : 500;
      return { x, y: 10, width: 10, height: 10 } as DOMRect;
    });
  };
  const receive = () => {
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2', one({ status: 'RECEIVED' }));
  };

  it('moves the boat within 15 seconds, and says so once', async () => {
    drawPlaces();
    await open('/map');
    expect(placeOf(/^Zoë/)).toBe('there');
    const before = times(ALL);
    await pass(15_000);
    // Nothing changed, so only that was asked.
    expect(times(MARK)).toBe(1);
    expect(times(ALL)).toBe(before);
    receive();
    await pass(15_000);
    expect(placeOf(/^Zoë/)).toBe('arrived');
    expect(animate).toHaveBeenCalled();
    expect(animate.mock.calls[0]?.[0]).toEqual([
      { transform: 'translate(-400px, 0px)' },
      { transform: 'translate(0, 0)' },
    ]);
    expect(main()).toContain('Changed: Zoë Invented, Harbour Medical, Received');
    animate.mockClear();
    await pass(60_000);
    expect(animate).not.toHaveBeenCalled();
  });

  it('puts the boat there at once for whoever wants less motion', async () => {
    drawPlaces();
    hasLessMotion = true;
    await open('/map');
    receive();
    await pass(15_000);
    expect(placeOf(/^Zoë/)).toBe('arrived');
    expect(animate).not.toHaveBeenCalled();
  });

  it('moves nothing when the place is the same', async () => {
    drawPlaces();
    await open('/map');
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2', one({ status: 'OPENED' }), one({ id: 'two', patient: 'New' }));
    await pass(15_000);
    expect(boats()).toHaveLength(2);
    expect(animate).not.toHaveBeenCalled();
    expect(main()).toContain('2 Requests have changed.');
  });

  it('keeps the keyboard at the boat, and at its island when it is gone', async () => {
    await open('/map');
    screen.getByRole('link', { name: /^Zoë/ }).focus();
    receive();
    await pass(15_000);
    expect(document.activeElement?.textContent).toMatch(/Received$/);
    answers[MARK] = mark('m3');
    answers[ALL] = map('m3', one({ id: 'two', patient: 'Another' }));
    await pass(15_000);
    expect(document.activeElement?.id).toBe('island-harbour');
    answers[MARK] = mark('m4');
    answers[ALL] = map('m4');
    screen.getByRole('link', { name: /^Another/ }).focus();
    await pass(15_000);
    expect(document.activeElement?.id).toBe('own-island');
  });

  it('is asked for as often as the server says', async () => {
    answers[ALL] = () => Response.json({ requests: [one()], now: now('m1', 40) });
    answers[MARK] = () => Response.json(now('m1', 5));
    await open('/map');
    await pass(39_000);
    expect(times(MARK)).toBe(0);
    await pass(1000);
    expect(times(MARK)).toBe(1);
    await pass(5000);
    expect(times(MARK)).toBe(2);
  });

  it('is not asked for in a hidden tab, and at once when it is seen again', async () => {
    await open('/map');
    await show('hidden');
    await pass(120_000);
    expect(times(MARK)).toBe(0);
    receive();
    await show('visible');
    expect(times(MARK)).toBe(1);
    expect(placeOf(/^Zoë/)).toBe('arrived');
  });

  it('is never undone by an older answer that comes late', async () => {
    await open('/map');
    let answerLate: (answer: Response) => void = () => undefined;
    answers[MARK] = () => new Promise((resolve) => (answerLate = resolve));
    await pass(15_000);
    receive();
    await show('visible');
    expect(placeOf(/^Zoë/)).toBe('arrived');
    answers[ALL] = map('m0', one({ status: 'READY_TO_SEND' }));
    const before = times(ALL);
    await act(async () => {
      answerLate(mark('m0')());
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(placeOf(/^Zoë/)).toBe('arrived');
    // The question that ended doesn't go on to load everything.
    expect(times(ALL)).toBe(before);
    expect(main()).not.toContain('Ready to send');
  });

  it('says every answer once, also the same words again, and never what is hidden', async () => {
    await open('/map');
    const news = () =>
      [...document.querySelectorAll('[aria-live] > span')].filter((one) => one.textContent);
    const next = async (value: string, ...requests: object[]) => {
      answers[MARK] = mark(value);
      answers[ALL] = map(value, ...requests);
      await pass(15_000);
      return news()[0];
    };
    const second = one({ id: 'two', patient: 'Mia Invented', reference: 'AAA-222' });
    const added = await next('m2', one(), second);
    expect(added?.textContent).toBe('New: Mia Invented, Harbour Medical, Sent');
    const gone = await next('m3', one());
    expect(gone?.textContent).toBe('Not open any more: Mia Invented, Harbour Medical, Sent');
    const two = [second, one({ id: 'three' })];
    const many = await next('m4', one(), ...two);
    const again = await next('m5', one());
    expect(again?.textContent).toBe('2 Requests have changed.');
    expect(again?.textContent).toBe(many?.textContent);
    // Another element, because the same text in the same one isn't read again.
    expect(again).not.toBe(many);

    await next('m6', one(), second);
    await press('Hide names');
    // Nothing happened, so nothing is said.
    expect(news()).toEqual([]);
    expect((await next('m7', one()))?.textContent).toBe(
      'Not open any more: AAA-222, Harbour Medical, Sent',
    );
    expect((await next('m8', one(), second))?.textContent).toBe(
      'New: AAA-222, Harbour Medical, Sent',
    );
    await press('Hide names');
    expect(news()).toEqual([]);
  });

  it('ends a movement at once when somebody wants less motion', async () => {
    drawPlaces();
    await open('/map');
    receive();
    await pass(15_000);
    expect(animate).toHaveBeenCalledOnce();
    const { cancel } = animate.mock.results[0]?.value as { cancel: () => void };
    expect(cancel).not.toHaveBeenCalled();
    hasLessMotion = true;
    for (const changed of motions) {
      changed();
    }
    expect(cancel).toHaveBeenCalledOnce();
  });

  const at = (id: string, name: string) =>
    one({ id: `at-${id}`, patient: `Pat ${id}`, oldPractice: { ...harbour, id, name } });
  const placesOf = () =>
    Object.fromEntries(
      [...document.querySelectorAll('[id^="island-"]')].map((island) => {
        const { gridRow, gridColumn } = island.closest('li')?.style ?? {};
        return [island.id, `${String(gridRow)}/${String(gridColumn)}`];
      }),
    );

  it('moves no island for a new one, also after the window was narrow', async () => {
    const [bay, cove] = [at('bay', 'Bay'), at('cove', 'Cove')];
    answers[ALL] = map('m1', bay, cove);
    await open('/map');
    const places = placesOf();
    expect(places).toEqual({ 'island-bay': '1/1', 'island-cove': '1/3' });
    // By name it comes before the others.
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2', at('alpine', 'Alpine'), bay, cove);
    await pass(15_000);
    const all = { ...places, 'island-alpine': '2/1' };
    expect(placesOf()).toEqual(all);
    await resizeTo(600);
    expect(placesOf()).toEqual({});
    await resizeTo(1366);
    expect(placesOf()).toEqual(all);
  });

  it('leaves no empty row when only a late island is still there', async () => {
    const many = Array.from({ length: 9 }, (_, index) => at(String(index), `Old ${String(index)}`));
    answers[ALL] = map('m1', ...many);
    await open('/map');
    expect(placesOf()['island-8']).toBe('5/1');
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2', ...many.slice(8));
    await pass(15_000);
    expect(placesOf()).toEqual({ 'island-8': '1/1' });
    expect(document.getElementById('own-island')?.closest('li')?.style.gridRow).toBe('1 / span 1');
  });

  it('draws the dotted lines again when an island goes elsewhere', async () => {
    const measured: (() => void)[] = [];
    vi.stubGlobal(
      'ResizeObserver',
      class {
        constructor(draw: () => void) {
          // As the browser does it for a new one.
          setTimeout(draw);
          measured.push(draw);
        }
        observe = vi.fn();
        disconnect = vi.fn();
      },
    );
    let x = 100;
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: Element,
    ) {
      return { x: this.id.startsWith('island-') ? x : 0, y: 0, width: 10, height: 10 } as DOMRect;
    });
    const line = () => document.querySelector('svg.absolute path')?.getAttribute('d');
    await open('/map');
    await pass(1);
    expect(line()).toBe('M5 5L105 5');
    // The same islands with the same sizes.
    x = 300;
    receive();
    await pass(15_000);
    await pass(1);
    expect(line()).toBe('M5 5L305 5');
  });

  it('asks for the own name again after a failure, with the next question', async () => {
    const name = answers[`GET ${P}`];
    answers[`GET ${P}`] = unreachable;
    await open('/map');
    expect(document.getElementById('own-island')?.textContent).toBe('Your practice');
    answers[`GET ${P}`] = name ?? unreachable;
    await pass(15_000);
    expect(document.getElementById('own-island')?.textContent).toContain('Invented Clinic');
    const before = times(`GET ${P}`);
    await pass(30_000);
    expect(times(`GET ${P}`)).toBe(before);
  });

  it('stops being asked for when the page is left', async () => {
    await open('/map');
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    await pass(0);
    await pass(60_000);
    expect(times(MARK)).toBe(0);
  });
});

describe('without the server', () => {
  it('says that the Map may be out of date, keeps it, and goes on by itself', async () => {
    await open('/map');
    expect(main()).not.toContain(OLD);
    answers[MARK] = unreachable;
    await pass(15_000);
    expect(main()).toContain(OLD);
    expect(boats()).toHaveLength(1);
    answers[MARK] = mark('m1');
    // After a failure the pause is longer.
    await pass(30_000);
    expect(main()).not.toContain(OLD);
  });

  it('says it too when no answer ever comes', async () => {
    await open('/map');
    answers[MARK] = () => new Promise(() => undefined);
    // As the browser does it when the time is over.
    vi.spyOn(AbortSignal, 'timeout').mockImplementation((time) => {
      const ends = new AbortController();
      setTimeout(() => {
        ends.abort();
      }, time);
      return ends.signal;
    });
    server.mockImplementation((request) => {
      asked.push(request.url);
      if (request.url.endsWith('/session')) {
        return Promise.resolve(session()());
      }
      return new Promise((_, reject) => {
        request.signal.addEventListener('abort', () => {
          reject(new Error('Over'));
        });
      });
    });
    await pass(15_000);
    await pass(15_000);
    expect(main()).toContain(OLD);
  });

  it('says why there is no Map yet, and tries again when asked', async () => {
    answers[ALL] = unreachable;
    await open('/map');
    expect(screen.getAllByRole('alert').map((place) => place.textContent)).toContain(
      words.requests.failed,
    );
    expect(main()).not.toContain(words.map.empty);
    answers[ALL] = map('m1', one());
    await press('Try again');
    expect(boats()).toHaveLength(1);
  });

  it('takes everything off the Map at a refusal, whatever the rest of the app does', async () => {
    const changed = vi.fn();
    render(
      <PrimeReactProvider value={PRIMEREACT}>
        <MemoryRouter>
          <RequestMap
            {...{ practice: PRACTICE, name: 'Invented Clinic', email: 'kim@clinic.example' }}
            {...{ slotsRef: { current: new Map() }, startAt: undefined, list: null }}
            statusText={() => 'Sent'}
            onAsk={() => undefined}
            onSessionChanged={changed}
          />
        </MemoryRouter>
      </PrimeReactProvider>,
    );
    await pass(0);
    expect(boats()).toHaveLength(1);
    answers[MARK] = problem(403, 'practice-suspended');
    await pass(15_000);
    expect(changed).toHaveBeenCalled();
    expect(boats()).toEqual([]);
  });

  it('shows nothing any more once the practice is suspended or somebody else is there', async () => {
    for (const refusal of [problem(403, 'practice-suspended'), problem(401, 'not-signed-in')]) {
      answers['GET session'] = session();
      answers[MARK] = mark('m1');
      await open('/map');
      answers[MARK] = refusal;
      // The session is asked about at the same time, and hasn't answered.
      await pass(14_000);
      answers['GET session'] = () => new Promise(() => undefined);
      await pass(1000);
      expect(boats()).toEqual([]);
      expect(main()).not.toContain('Zoë');
      cleanup();
    }
  });
});

describe('asking again and again', () => {
  it('waits longer after each failure, up to a minute, and not the same for everybody', async () => {
    const random = vi.spyOn(Math, 'random').mockReturnValue(1);
    await open('/map');
    answers[MARK] = unreachable;
    await pass(15_000);
    expect(times(MARK)).toBe(1);
    for (const wait of [30_000, 60_000, 60_000]) {
      const before = times(MARK);
      await pass(wait - 1);
      expect(times(MARK)).toBe(before);
      await pass(1);
      expect(times(MARK)).toBe(before + 1);
    }
    // The next wait was chosen already, and the one after it is shorter by chance.
    random.mockReturnValue(0);
    await pass(60_000);
    const before = times(MARK);
    await pass(48_000);
    expect(times(MARK)).toBe(before + 1);
    // With an answer, all is as it was.
    answers[MARK] = mark('m1');
    await pass(48_000);
    expect(times(MARK)).toBe(before + 2);
    await pass(15_000);
    expect(times(MARK)).toBe(before + 3);
    // So the next failure is the first one again.
    answers[MARK] = unreachable;
    await pass(15_000);
    await pass(24_000);
    expect(times(MARK)).toBe(before + 5);
  });

  it('is never more often than every five seconds', async () => {
    answers[MARK] = () => Response.json(now('m1', 1));
    await open('/map');
    await pass(15_000);
    expect(times(MARK)).toBe(1);
    await pass(4999);
    expect(times(MARK)).toBe(1);
    await pass(1);
    expect(times(MARK)).toBe(2);
  });

  it('begins only once the tab is seen', async () => {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    await open('/map');
    await pass(60_000);
    expect(times(ALL)).toBe(0);
    await show('visible');
    expect(boats()).toHaveLength(1);
  });

  it.each(['/map', '/requests'])('can be stopped on %s, and then asked for', async (address) => {
    const name = 'Stop updating by itself';
    const isPressed = () =>
      screen.getByRole('button', { name }).getAttribute('aria-pressed') === 'true';
    await open(address);
    expect(isPressed()).toBe(false);
    expect(screen.queryByRole('button', { name: 'Check now' })).toBeNull();
    await press(name);
    expect(isPressed()).toBe(true);
    const sessions = times('GET session');
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2', one({ status: 'RECEIVED' }));
    answers[LIST] = list('m2', { status: 'RECEIVED' });
    await pass(120_000);
    await show('hidden');
    await show('visible');
    expect(times(MARK)).toBe(0);
    // Whether somebody is still signed in is another question.
    expect(times('GET session')).toBeGreaterThan(sessions);
    expect(main()).not.toContain('Received');

    await press('Check now');
    expect(times(MARK)).toBe(1);
    expect(main()).toContain('Received');
    expect(main()).toContain(words.requests.checked);
    await pass(120_000);
    expect(times(MARK)).toBe(1);

    answers[MARK] = unreachable;
    await press('Check now');
    // It doesn't promise to go on by itself.
    expect(main()).toContain(words.requests.oldPaused);
    expect(main()).not.toContain(OLD);
    answers[MARK] = mark('m2');
    await press(name);
    // At once, and then as before.
    expect(times(MARK)).toBe(3);
    expect(main()).not.toContain(words.requests.oldPaused);
    await pass(15_000);
    expect(times(MARK)).toBe(4);
  });

  it('is on again on the next page, and finished Requests have nothing to stop', async () => {
    await open('/map');
    await press('Stop updating by itself');
    fireEvent.click(screen.getByRole('link', { name: 'All requests' }));
    await pass(0);
    const button = () => screen.queryByRole('button', { name: 'Stop updating by itself' });
    expect(button()?.getAttribute('aria-pressed')).toBe('false');
    fireEvent.click(screen.getByRole('link', { name: 'Finished requests' }));
    await pass(0);
    expect(button()).toBeNull();
  });
});

describe('too many open Requests', () => {
  const none = { askAgainSeconds: 15 };

  it('are a list with the reason, until the Map can show them again', async () => {
    answers[ALL] = () => Response.json({ requests: [], now: none });
    answers[MARK] = () => Response.json(none);
    answers[LIST] = () => Response.json({ requests: [row()], next: null, now: null });
    await open('/map');
    expect(main()).toContain(words.map.tooMany);
    expect(main()).toContain(words.requests.tooMany);
    expect(main()).not.toContain(words.map.empty);
    expect(main()).toContain('4 days');
    const [all, lists] = [times(ALL), times(LIST)];
    await pass(30_000);
    expect(times(MARK)).toBe(2);
    expect([times(ALL), times(LIST)]).toEqual([all, lists]);
    answers[MARK] = mark('m1');
    answers[ALL] = map('m1', one());
    await pass(15_000);
    expect(main()).not.toContain(words.map.tooMany);
    expect(boats()).toHaveLength(1);
    // And back.
    answers[MARK] = () => Response.json(none);
    answers[ALL] = () => Response.json({ requests: [], now: none });
    await pass(15_000);
    expect(main()).toContain(words.map.tooMany);
  });

  it('are said on the list, which only a press renews', async () => {
    answers[LIST] = () => Response.json({ requests: [row()], next: null, now: null });
    await open('/requests');
    expect(main()).toContain(words.requests.tooMany);
    await pass(60_000);
    expect(times(MARK)).toBe(0);
    await press('Stop updating by itself');
    answers[MARK] = () => Response.json(none);
    answers[LIST] = () =>
      Response.json({ requests: [row({ status: 'RECEIVED' })], next: null, now: null });
    await press('Check now');
    expect(main()).toContain('Received');
    expect(main()).not.toContain(words.requests.renewed);
  });

  it('are not said of the finished ones', async () => {
    answers[LIST] = () => Response.json({ requests: [row()], next: null, now: null });
    await open('/requests/finished');
    expect(main()).toContain('Zoë');
    expect(main()).not.toContain(words.requests.tooMany);
  });
});

describe('the keyboard is never lost', () => {
  const focused = () =>
    document.activeElement?.closest('[data-request]')?.getAttribute('data-request');

  it('goes to the same Request when the window gets narrow or wide', async () => {
    const two = one({ id: 'two', patient: 'Mia Invented' });
    answers[ALL] = map('m1', one(), two);
    answers[LIST] = list('m1', {}, two);
    await open('/map');
    screen.getByRole('link', { name: /^Mia/ }).focus();
    await resizeTo(600);
    expect(screen.queryByRole('list', { name: 'Map' })).toBeNull();
    expect(focused()).toBe('two');
    await resizeTo(1366);
    expect(boats()).toHaveLength(2);
    expect(focused()).toBe('two');
    // It isn't there any more.
    answers[LIST] = list('m2', {});
    await resizeTo(600);
    expect(document.activeElement?.tagName).toBe('H1');
  });

  it('finds the Request in a later part of the list', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    await open('/map');
    screen.getByRole('link', { name: /^Zoë/ }).focus();
    answers[LIST] = async (request) => {
      const { after } = (await request.json()) as { after?: object };
      return Response.json(
        after
          ? { requests: [row()], next: null, now: null }
          : { requests: [row({ id: 'a' })], next, now: now('m1') },
      );
    };
    await resizeTo(600);
    expect(focused()).toBe('one');
  });

  it('goes on after "Try again", and when the way past the Map goes', async () => {
    answers[ALL] = unreachable;
    await open('/map');
    screen.getByRole('button', { name: 'Try again' }).focus();
    answers[ALL] = map('m1', one());
    await press('Try again');
    expect(document.activeElement?.id).toBe('own-island');
    screen.getByRole('link', { name: 'Skip the Map' }).focus();
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2');
    await pass(15_000);
    expect(document.activeElement?.id).toBe('own-island');
  });

  it('goes on when the island that has it goes', async () => {
    await open('/map');
    document.getElementById('island-harbour')?.focus();
    answers[MARK] = mark('m2');
    answers[ALL] = map('m2');
    await pass(15_000);
    expect(document.activeElement?.id).toBe('own-island');
  });

  it('goes to the last row when the button for more goes', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    answers[LIST] = () => Response.json({ requests: [row()], next, now: now('m1') });
    await open('/requests');
    screen.getByRole('button', { name: 'Show more Requests' }).focus();
    answers[MARK] = mark('m2');
    answers[LIST] = list('m2', {}, { id: 'two', patient: 'Mia Invented' });
    await pass(15_000);
    expect(screen.queryByRole('button', { name: 'Show more Requests' })).toBeNull();
    expect(focused()).toBe('two');
  });
});

describe('"Hide names"', () => {
  const pressed = () =>
    screen.getByRole('button', { name: 'Hide names' }).getAttribute('aria-pressed');

  it('shows References in both views until it is pressed again', async () => {
    answers[LIST] = list('m1', {});
    await open('/map');
    expect(pressed()).toBe('false');
    await press('Hide names');
    expect(pressed()).toBe('true');
    expect(boats()).toEqual(['7KQ-4TX, Harbour Medical, Sent']);
    expect(main()).not.toContain('Zoë');
    fireEvent.click(screen.getByRole('link', { name: 'All requests' }));
    await pass(0);
    expect(screen.getByRole('link', { name: '7KQ-4TX' }).getAttribute('href')).toBe(
      '/requests/one',
    );
    expect(main()).not.toContain('Zoë');
    fireEvent.click(screen.getByRole('link', { name: 'Finished requests' }));
    await pass(0);
    expect(main()).toContain('7KQ-4TX');
    expect(main()).not.toContain('Zoë');
    await press('Hide names');
    expect(main()).toContain('Zoë Invented');
  });

  it('is remembered on this computer, and only that', async () => {
    await open('/map');
    await press('Hide names');
    // The other one is of light and dark, as before.
    expect(Object.entries(localStorage).sort()).toEqual([
      ['hide-names', 'yes'],
      ['mode', 'system'],
    ]);
    cleanup();
    // The first thing that is drawn has no names either.
    await open('/requests');
    expect(main()).not.toContain('Zoë');
    await press('Hide names');
    expect(localStorage.getItem('hide-names')).toBeNull();
  });

  it('counts in another tab at once', async () => {
    await open('/map');
    act(() => {
      localStorage.setItem('hide-names', 'yes');
      window.dispatchEvent(new StorageEvent('storage', { key: 'hide-names' }));
    });
    expect(main()).not.toContain('Zoë');
  });

  it('works without storage too', async () => {
    await open('/map');
    const blocked = () => {
      throw new Error('Blocked');
    };
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(blocked);
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(blocked);
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(blocked);
    await press('Hide names');
    expect(main()).not.toContain('Zoë');
    await press('Hide names');
    expect(main()).toContain('Zoë');
  });

  it('works when it can be read and not written, whatever was kept', async () => {
    localStorage.setItem('hide-names', 'yes');
    await open('/map');
    const full = () => {
      throw new Error('Full');
    };
    const writes = [
      vi.spyOn(Storage.prototype, 'setItem').mockImplementation(full),
      vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(full),
    ];
    await press('Hide names');
    expect(main()).toContain('Zoë');
    await press('Hide names');
    expect(main()).not.toContain('Zoë');
    await press('Hide names');
    expect(main()).toContain('Zoë');
    // Another tab could write.
    act(() => {
      window.dispatchEvent(new StorageEvent('storage', { key: 'hide-names' }));
    });
    expect(main()).not.toContain('Zoë');
    for (const write of writes) {
      write.mockRestore();
    }
    await press('Hide names');
    expect(localStorage.getItem('hide-names')).toBeNull();
    expect(main()).toContain('Zoë');
  });

  it('is what was kept again as soon as it can be written', async () => {
    await open('/map');
    const write = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('Full');
    });
    await press('Hide names');
    expect(main()).not.toContain('Zoë');
    write.mockRestore();
    await press('Hide names');
    expect(main()).toContain('Zoë');
    await press('Hide names');
    expect(localStorage.getItem('hide-names')).toBe('yes');
    cleanup();
    localStorage.clear();
    await open('/map');
    expect(main()).toContain('Zoë');
  });

  it("leaves the Request's own page as it is", async () => {
    localStorage.setItem('hide-names', 'yes');
    answers[OPEN] = () =>
      Response.json({
        ...{ ...row(), pack: 'pack-of-one', packVersion: 1, canCheckPatient: false, missing: [] },
        ...{ waiting, notBelieved: false, dateOfBirth: '1961-04-03', phone: '0491570006' },
        ...{ someoneElseSigns: false, answers: [], history: [], moreHistory: false },
        ...{
          notes: [],
          moreNotes: false,
          refusedToo: [],
          perhapsWrong: [],
          rounds: [],
          ended: [],
          askedFiles: [],
        },
        oldPractice: {
          ...{ ...harbour, phone: '0255501234', listing: 'https://a.example/' },
          emailState: 'NOT_CONFIRMED',
        },
      });
    await open('/requests/one');
    expect(main()).toContain('Zoë Invented');
    expect(main()).toContain('3 April 1961');
  });
});

describe('a narrow window', () => {
  it('has the list with a sentence, and the Map comes back with the room', async () => {
    width = 683;
    await open('/map');
    expect(heading()).toBe('Map');
    expect(main()).toContain(words.map.narrow);
    expect(main()).toContain('4 days');
    expect(times(ALL)).toBe(0);
    await press('Hide names');
    await resizeTo(1366);
    expect(main()).not.toContain(words.map.narrow);
    expect(boats()).toEqual(['7KQ-4TX, Harbour Medical, Sent']);
    await resizeTo(899);
    expect(main()).toContain(words.map.narrow);
  });

  it('is one with larger letters too', async () => {
    letters = 24;
    width = 1349;
    await open('/map');
    expect(main()).toContain(words.map.narrow);
    await resizeTo(1350);
    expect(main()).not.toContain(words.map.narrow);
  });
});

describe('the list of open Requests', () => {
  const names = () =>
    screen.getAllByRole('listitem').map((item) => within(item).getByRole('link').textContent);

  it('shows a change by itself, and keeps the keyboard', async () => {
    await open('/requests');
    screen.getByRole('link', { name: 'Zoë Invented' }).focus();
    await pass(15_000);
    const before = times(LIST);
    expect(times(MARK)).toBe(1);
    answers[MARK] = mark('m2');
    answers[LIST] = list('m2', { id: 'new', patient: 'Newest' }, { status: 'RECEIVED' });
    await pass(15_000);
    expect(times(LIST)).toBe(before + 1);
    expect(names()).toEqual(['Newest', 'Zoë Invented']);
    expect(main()).toContain('Received');
    expect(document.activeElement?.textContent).toBe('Zoë Invented');
    await pass(15_000);
    expect(times(LIST)).toBe(before + 1);
    // Once that row is gone, the keyboard isn't lost.
    answers[MARK] = mark('m3');
    answers[LIST] = list('m3', { id: 'new', patient: 'Newest' });
    await pass(15_000);
    expect(names()).toEqual(['Newest']);
    expect(document.activeElement?.tagName).toBe('H1');
  });

  it('says that it may be out of date', async () => {
    await open('/requests');
    answers[MARK] = unreachable;
    await pass(15_000);
    expect(main()).toContain(OLD);
    answers[MARK] = mark('m2');
    answers[LIST] = unreachable;
    await pass(30_000);
    expect(main()).toContain(OLD);
    answers[LIST] = list('m2', { status: 'RECEIVED' });
    await pass(60_000);
    expect(main()).not.toContain(OLD);
    expect(main()).toContain('Received');
  });

  it('loads as much again as was there', async () => {
    const part = (value: string, id: string, next: object | null, first: boolean) =>
      Response.json({ requests: [row({ id, patient: id })], next, now: first ? now(value) : null });
    let parts: (() => Response)[] = [];
    answers[LIST] = () => parts.shift()?.() ?? new Response(null, { status: 500 });
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    // React asks twice in tests.
    parts = [() => part('m1', 'a', next, true), () => part('m1', 'a', next, true)];
    await open('/requests');
    parts = [() => part('m1', 'b', null, false)];
    await press('Show more Requests');
    expect(names()).toEqual(['a', 'b']);
    answers[MARK] = mark('m2');
    parts = [() => part('m2', 'c', next, true), () => part('m2', 'b', null, false)];
    await pass(15_000);
    expect(names()).toEqual(['c', 'b']);
  });

  it('lets a press come before a question of its own', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    const first = (value: string, id: string) =>
      Response.json({ requests: [row({ id, patient: id })], next, now: now(value) });
    answers[LIST] = () => first('m1', 'a');
    await open('/requests');
    let answerLate: (answer: Response) => void = () => undefined;
    answers[MARK] = mark('m2');
    answers[LIST] = () => new Promise((resolve) => (answerLate = resolve));
    await pass(15_000);
    answers[LIST] = () =>
      Response.json({ requests: [row({ id: 'b', patient: 'b' })], next: null, now: null });
    await press('Show more Requests');
    expect(names()).toEqual(['a', 'b']);
    await act(async () => {
      answerLate(first('m2', 'late'));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(names()).toEqual(['a', 'b']);
    // It is asked for again later.
    answers[LIST] = () =>
      Response.json({
        requests: ['a', 'c'].map((id) => row({ id, patient: id })),
        next: null,
        now: now('m2'),
      });
    await pass(15_000);
    expect(names()).toEqual(['a', 'c']);
  });

  it('says that it changed, each time', async () => {
    await open('/requests');
    const news = () => screen.queryByText(words.requests.renewed);
    expect(news()).toBeNull();
    answers[MARK] = mark('m2');
    answers[LIST] = list('m2', { status: 'OPENED' });
    await pass(15_000);
    const first = news();
    expect(first?.closest('[aria-live="polite"]')).not.toBeNull();
    await pass(15_000);
    expect(news()).toBe(first);
    answers[MARK] = mark('m3');
    answers[LIST] = list('m3', { status: 'RECEIVED' });
    await pass(15_000);
    expect(news()).not.toBeNull();
    expect(news()).not.toBe(first);
  });

  it('keeps its rows when a later part fails or takes too long', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    const first = (value: string) =>
      Response.json({ requests: [row({ id: 'a', patient: 'a' })], next, now: now(value) });
    const second = () =>
      Response.json({ requests: [row({ id: 'b', patient: 'b' })], next: null, now: null });
    answers[LIST] = () => first('m1');
    await open('/requests');
    answers[LIST] = second;
    await press('Show more Requests');
    expect(names()).toEqual(['a', 'b']);

    answers[MARK] = mark('m2');
    let parts: (() => Response | Promise<Response>)[] = [() => first('m2'), unreachable];
    answers[LIST] = () => parts.shift()?.() ?? unreachable();
    await pass(15_000);
    expect(names()).toEqual(['a', 'b']);
    expect(main()).toContain(OLD);

    // It is tried again, because the mark is the old one, and this time a part never comes.
    const over = new AbortController();
    const timeout = vi.spyOn(AbortSignal, 'timeout').mockReturnValue(over.signal);
    parts = [
      () => first('m2'),
      () =>
        new Promise<Response>((_, reject) => {
          over.signal.addEventListener('abort', () => {
            reject(new Error('Over'));
          });
        }),
    ];
    await pass(30_000);
    expect(parts).toEqual([]);
    await act(async () => {
      over.abort();
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(names()).toEqual(['a', 'b']);
    expect(main()).toContain(OLD);

    timeout.mockRestore();
    parts = [() => first('m2'), second];
    await pass(60_000);
    expect(parts).toEqual([]);
    expect(main()).not.toContain(OLD);
  });

  it('moves no row under a pointer', async () => {
    await open('/requests');
    const link = screen.getByRole('link', { name: 'Zoë Invented' });
    const next = (value: string, status: string) => {
      answers[MARK] = mark(value);
      answers[LIST] = list(value, { status });
    };
    next('m2', 'OPENED');
    await pass(14_900);
    fireEvent.pointerMove(link);
    await pass(100);
    expect(times(MARK)).toBe(1);
    expect(main()).not.toContain('Opened');
    await pass(800);
    expect(main()).not.toContain('Opened');
    await pass(100);
    expect(main()).toContain('Opened');

    // For as long as it is pressed, and a second after that.
    next('m3', 'RECEIVED');
    await pass(14_000);
    fireEvent.pointerDown(link);
    await pass(5000);
    expect(main()).not.toContain('Received');
    fireEvent.pointerUp(document.body);
    await pass(900);
    expect(main()).not.toContain('Received');
    await pass(300);
    expect(main()).toContain('Received');

    // But never for longer than one interval.
    next('m4', 'REFUSED');
    fireEvent.pointerDown(link);
    await pass(29_000);
    expect(main()).not.toContain('Refused');
    await pass(1300);
    expect(main()).toContain('Refused');
    fireEvent.pointerUp(link);

    // Elsewhere on the page it may move.
    next('m5', 'BEING_CHECKED');
    await pass(14_000);
    for (let count = 0; count < 12; count++) {
      fireEvent.pointerMove(screen.getByRole('heading', { level: 1 }));
      await pass(100);
    }
    expect(main()).toContain('Being checked');
  });

  it('says nothing about a change that a press took the place of', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    answers[LIST] = () => Response.json({ requests: [row()], next, now: now('m1') });
    await open('/requests');
    answers[MARK] = mark('m2');
    await pass(14_900);
    fireEvent.pointerMove(screen.getByRole('link', { name: 'Zoë Invented' }));
    await pass(100);
    answers[LIST] = () =>
      Response.json({ requests: [row({ id: 'b', patient: 'b' })], next: null, now: null });
    await press('Show more Requests');
    await pass(2000);
    expect(names()).toEqual(['Zoë Invented', 'b']);
    expect(main()).not.toContain(words.requests.renewed);
  });

  it('takes the rows away at once when the mark is refused', async () => {
    for (const refusal of [problem(403, 'practice-suspended'), problem(401, 'not-signed-in')]) {
      answers['GET session'] = session();
      answers[MARK] = mark('m1');
      await open('/requests');
      expect(main()).toContain('Zoë');
      answers[MARK] = refusal;
      await pass(14_000);
      // The session is asked about at the same time, and hasn't answered.
      answers['GET session'] = () => new Promise(() => undefined);
      await pass(1000);
      expect(times(MARK)).toBeGreaterThan(0);
      expect(main()).not.toContain('Zoë');
      cleanup();
    }
  });

  it.each([
    ['practice-suspended', 403],
    ['not-signed-in', 401],
  ])('has no row after %s, whatever the rest of the app does', async (code, status) => {
    const changed = vi.fn();
    render(
      <PrimeReactProvider value={PRIMEREACT}>
        <MemoryRouter>
          <RequestList
            {...{ practice: PRACTICE, email: 'kim@clinic.example', list: 'OPEN' }}
            onSessionChanged={changed}
          />
        </MemoryRouter>
      </PrimeReactProvider>,
    );
    await pass(0);
    expect(names()).toEqual(['Zoë Invented']);
    answers[MARK] = problem(status, code);
    answers['GET session'] = session({ email: 'somebody.else@clinic.example' });
    await pass(15_000);
    expect(changed).toHaveBeenCalled();
    expect(screen.queryAllByRole('listitem')).toEqual([]);
    expect(document.body.textContent).not.toContain('Zoë');
  });

  it('forgets where somebody was once the wide Map was open', async () => {
    const next = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'a' };
    const follow = async (name: string) => {
      fireEvent.click(screen.getByRole('link', { name }));
      await pass(0);
    };
    answers[LIST] = async (request) => {
      const { after } = (await request.json()) as { after?: object };
      return Response.json(
        after
          ? { requests: [row({ id: 'b', patient: 'b' })], next: null, now: null }
          : { requests: [row()], next, now: now('m1') },
      );
    };
    await open('/requests');
    await press('Show more Requests');
    expect(names()).toHaveLength(2);
    // Its own page doesn't open here, and that is enough to go on.
    answers[OPEN] = problem(404, 'not-found');
    await follow('Zoë Invented');
    await act(async () => {
      window.history.pushState(null, '', '/map');
      window.dispatchEvent(new PopStateEvent('popstate'));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(heading()).toBe('Map');
    const before = times(LIST);
    await follow('All requests');
    expect(document.activeElement?.tagName).toBe('H1');
    expect(times(LIST)).toBe(before + 2); // React asks twice in tests
    expect(names()).toHaveLength(1);
  });
});
