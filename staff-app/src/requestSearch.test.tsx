import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { FoundRequests } from './api/requests';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import { forgetPlace } from './features/requests/keptPlace';
import { forgetSearch } from './features/requests/keptSearch';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';

/** Searching and filtering the Requests (Story 5.8). */

const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
const EMAIL = 'kim@clinic.example';
const P = `practices/${PRACTICE}`;
const SEARCH = `POST ${P}/requests/search`;
const LIST = `POST ${P}/requests/list`;
const OPEN = `POST ${P}/requests/one/open`;
/** So long the page waits after the last letter. */
const PAUSE = 300;
const OURS = nameOfPalette(LAVENDER);

type Hit = FoundRequests['found'][number];
type Place = NonNullable<FoundRequests['next']>;
type Row = Hit['request'];

interface Question {
  text: string;
  statuses: string[];
  rows: number;
  after?: Place;
}
type Answer = (body: unknown, request: Request) => Response | Promise<Response>;

const problem =
  (status: number, code: string): Answer =>
  () =>
    Response.json(
      { type: 'about:blank', status, code },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const unreachable: Answer = () => Promise.reject(new TypeError('Invented'));
const session =
  (more: object = {}): Answer =>
  () =>
    Response.json({
      ...{ role: 'STAFF', state: 'SIGNED_IN', practice: PRACTICE, email: EMAIL },
      ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
      ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, suspended: false, helpEnded: false },
      ...{ newRequestsStopped: false, timeZone: 'Australia/Sydney' },
      ...more,
    });
const harbour: Row['oldPractice'] = { name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' };
const row = (id: string, more: Partial<Row> = {}): Row => ({
  ...{ id, reference: `7KQ-4T${id.length.toString()}`, patient: `Found ${id}`, status: 'SENT' },
  ...{ oldPractice: harbour, aboutToLeave: false, locked: false, onHold: false },
  ...{ hasNotes: false, toSendAgain: false, needsAction: false },
  ...{ since: '2026-12-20T13:30:00Z', days: 4 },
  ...more,
});
const hit = (id: string, more: Partial<Row> = {}, about: Partial<Hit> = {}): Hit => ({
  ...{ request: row(id, more), similar: false, byPreviousName: false },
  ...about,
});
/** Exactly as the server says it, so that nothing here fits only the page. */
const answerOf = (found: Hit[], more: Partial<FoundRequests> = {}) => {
  const answer: FoundRequests = {
    ...{ found, count: found.length, tooShort: false, tooLong: false, tooMany: false },
    ...{ askAgainSeconds: 15, ...more },
  };
  return Response.json(answer);
};
const after = (id: string): Place => ({
  ...{ rank: 0, finished: false },
  place: { day: '2026-12-24', since: '2026-12-20T01:00:00.123456Z', id },
});
const finds =
  (...found: Hit[]): Answer =>
  () =>
    answerOf(found);
/** So many of these as were asked for, from where that was. */
const serves =
  (all: Hit[]): Answer =>
  (body) => {
    const { rows, after: from } = body as Question;
    const start = all.findIndex(({ request }) => request.id === from?.place.id) + 1;
    const found = all.slice(start, start + rows);
    const last = found.at(-1)?.request.id;
    const isMore = last !== undefined && start + rows < all.length;
    return answerOf(found, { count: all.length, ...(isMore && { next: after(last) }) });
  };
const hits = (count: number, name = 'row') =>
  Array.from({ length: count }, (_, index) => hit(`${name}${String(index)}`));
/** An answer that comes when the test says so. */
function later() {
  const answers: ((answer: Response) => void)[] = [];
  return {
    answers,
    answer: (() => new Promise((resolve) => answers.push(resolve))) satisfies Answer,
  };
}

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, Answer>;
let isWide: boolean;
let widths: Set<() => void>;
let asked: { what: string; url: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const main = () => screen.getByRole('main').textContent;
const box = () => screen.getByRole<HTMLInputElement>('textbox', { name: words.search.label });
const questions = () =>
  asked.filter(({ what }) => what === SEARCH).map(({ body }) => body as Question);
const patients = () =>
  screen.queryAllByRole('listitem').map((one) => within(one).getByRole('link').textContent);
const counted = (count: number) =>
  (count === 1 ? words.search.found_one : words.search.found_other).replace(
    '{{count}}',
    count.toString(),
  );
/** What a screen reader hears by itself. */
const said = () =>
  [...document.querySelectorAll('[aria-live="polite"]')].map((one) => one.textContent).join('|');
const typeOnly = (text: string) => {
  fireEvent.change(box(), { target: { value: text } });
};
async function look(text: string) {
  typeOnly(text);
  await pass(PAUSE);
}
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function openStatuses() {
  const details = document.querySelector('details');
  if (!details) {
    throw new Error('No statuses');
  }
  details.open = true;
  fireEvent(details, new Event('toggle'));
  await pass(0);
}
async function tick(name: string) {
  fireEvent.click(screen.getByRole('checkbox', { name }));
  await pass(PAUSE);
}
async function open(address = '/requests') {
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
/** By a link or the Back button, without loading the app again. */
async function go(address: string) {
  act(() => {
    window.history.pushState(null, '', address);
    window.dispatchEvent(new PopStateEvent('popstate'));
  });
  await pass(0);
}
async function widen(to: boolean) {
  isWide = to;
  act(() => {
    for (const changed of widths) {
      changed();
    }
  });
  await pass(0);
}
/** Somebody comes back to this tab, so it asks who is signed in. */
async function comeBack() {
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  // Of an earlier test.
  forgetSearch();
  forgetPlace();
  asked = [];
  isWide = true;
  widths = new Set();
  vi.stubGlobal('matchMedia', (query: string) => ({
    get matches() {
      return !query.includes('min-width') || isWide;
    },
    addEventListener: (_: string, changed: () => void) => widths.add(changed),
    removeEventListener: (_: string, changed: () => void) => widths.delete(changed),
  }));
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe = vi.fn();
      disconnect = vi.fn();
    },
  );
  answers = {
    'GET session': session(),
    [`GET ${P}`]: () =>
      Response.json({
        name: 'Invented Clinic',
        check: { version: 1, checked: true, stopped: false, changed: [] },
      }),
    [LIST]: () =>
      Response.json({
        ...{ requests: [row('listed', { patient: 'Listed' })], next: null },
        now: { mark: 'm1', askAgainSeconds: 15 },
      }),
    [`GET ${P}/requests/open/mark`]: () => Response.json({ mark: 'm1', askAgainSeconds: 15 }),
    [`GET ${P}/requests/open`]: () =>
      Response.json({
        requests: [row('boat', { patient: 'Boat' })],
        now: { mark: 'm1', askAgainSeconds: 15 },
      }),
    [OPEN]: problem(404, 'NOT_FOUND'),
    [SEARCH]: finds(hit('one')),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const text = await request.text();
    const body: unknown = text ? JSON.parse(text) : undefined;
    asked.push({ what, url: request.url, body });
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer(body, request);
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('a search', () => {
  it('waits until nobody types, then takes the place of the list', async () => {
    await open();
    expect(patients()).toEqual(['Listed']);
    typeOnly('Fo');
    await pass(PAUSE - 1);
    typeOnly('Found');
    await pass(PAUSE - 1);
    expect(questions()).toEqual([]);
    await pass(1);
    expect(questions()).toEqual([{ text: 'Found', statuses: [], rows: 50 }]);
    expect(patients()).toEqual(['Found one']);
    expect(main()).toContain(words.search.about);
    expect(main()).toContain(counted(1));
  });

  it('has its words in the body only', async () => {
    const MARKED = 'Zq-marked O’Name';
    const logged = (['log', 'info', 'warn', 'error', 'debug'] as const).map((name) =>
      vi.spyOn(console, name).mockImplementation(vi.fn()),
    );
    await open();
    await look(MARKED);
    answers[SEARCH] = problem(500, 'SERVER_ERROR');
    await look(`${MARKED} again`);
    // The browser would put them into the address.
    expect(fireEvent.submit(screen.getByRole('search'))).toBe(false);
    expect(questions().map(({ text }) => text)).toEqual([MARKED, `${MARKED} again`]);
    const elsewhere = [
      ...asked.map(({ url }) => decodeURIComponent(url)),
      ...asked.filter(({ what }) => what !== SEARCH).map(({ body }) => JSON.stringify(body)),
      ...[decodeURIComponent(window.location.href), document.title, document.cookie],
      ...[JSON.stringify(window.history.state)],
      ...[localStorage, sessionStorage].map((one) => JSON.stringify(Object.entries(one))),
      ...logged.flatMap(({ mock }) => mock.calls.map((call) => JSON.stringify(call))),
    ].join('\n');
    expect(elsewhere).not.toContain('marked');
  });

  it('marks what has finished and what is only similar, in words', async () => {
    answers[SEARCH] = finds(
      hit('open'),
      hit('complete', { status: 'COMPLETE' }),
      hit('closed', { status: 'CLOSED' }, { similar: true }),
      hit('before', {}, { byPreviousName: true }),
    );
    await open();
    await look('Found');
    const marks = screen
      .getAllByRole('listitem')
      .map((one) =>
        [words.search.finished, words.search.similar, words.search.byPreviousName].filter((mark) =>
          within(one).queryByText(mark),
        ),
      );
    expect(marks).toEqual([
      [],
      [words.search.finished],
      [words.search.finished, words.search.similar],
      [words.search.byPreviousName],
    ]);
    expect(main()).toContain(words.search.similarHelp);
    answers[SEARCH] = finds(hit('open'));
    await look('Found o');
    expect(main()).not.toContain(words.search.similarHelp);
  });

  it.each([
    ['tooShort', { tooShort: true }],
    ['tooLong', { tooLong: true }],
    ['tooMany', { tooMany: true }],
  ] as const)('says %s, and not that there is none', async (text, more) => {
    answers[SEARCH] = () => answerOf([], more);
    await open();
    await look('x');
    expect(main()).toContain(words.search[text]);
    expect(main()).not.toContain(words.search.none);
    expect(main()).not.toContain(words.search.check);
    expect(patients()).toEqual([]);
  });

  it('says what helps when there is none', async () => {
    answers[SEARCH] = finds();
    await open();
    await look('Nobody');
    expect(main()).toContain(words.search.none);
    expect(main()).toContain(words.search.check);
    expect(main()).not.toContain(words.search.checkStatuses);
    await openStatuses();
    await tick(words.request.status.SENT);
    expect(main()).toContain(words.search.checkStatuses);
  });

  it('of spaces only shows the list', async () => {
    await open();
    await look('   ');
    expect(questions()).toEqual([]);
    expect(patients()).toEqual(['Listed']);
  });

  it('says the number once', async () => {
    const { answers: open1, answer } = later();
    answers[SEARCH] = answer;
    await open();
    await look('Found');
    expect(said()).toContain(words.search.searching);
    open1[0]?.(answerOf([hit('one'), hit('two')]));
    await pass(0);
    expect(said().split(counted(2))).toHaveLength(2);
    expect(said()).not.toContain(words.search.searching);
    answers[SEARCH] = finds(hit('one'), hit('two'));
    await pass(15_000);
    // The same text in the same place is not said again.
    expect(said().split(counted(2))).toHaveLength(2);
    expect(said()).not.toContain(words.requests.renewed);
  });

  it('shows names as the choice for the lists says', async () => {
    await open();
    await look('Found');
    await press(words.requests.hideNames);
    expect(patients()).toEqual(['7KQ-4T3']);
  });
});

describe('hidden names', () => {
  const hidden = () => screen.queryByText(words.search.hidden);
  /** Nothing on the page has them, also not in an attribute. */
  const isGone = (text: string) => {
    expect(box().value).toBe('');
    expect(document.documentElement.outerHTML).not.toContain(text);
    expect(hidden()).toBeTruthy();
  };

  it('hide the words that were typed until the field has the keyboard', async () => {
    await open();
    act(() => {
      box().focus();
    });
    await look('Marked');
    await press(words.requests.hideNames);
    // Pressing takes the keyboard, which a test must say.
    act(() => {
      screen.getByRole('button', { name: words.requests.hideNames }).focus();
    });
    isGone('Marked');
    expect(patients()).toEqual(['7KQ-4T3']);
    act(() => {
      box().focus();
    });
    expect(box().value).toBe('Marked');
    expect(hidden()).toBeNull();
    // What is typed now goes on from there.
    await look('Marked more');
    expect(questions().map(({ text }) => text)).toEqual(['Marked', 'Marked more']);
    act(() => {
      box().blur();
    });
    isGone('Marked');
    // The same search is still asked again.
    await pass(15_000);
    expect(questions().at(-1)?.text).toBe('Marked more');
    await press(words.requests.hideNames);
    expect(box().value).toBe('Marked more');
    expect(hidden()).toBeNull();
  });

  it('hide them also after coming back from a Request and on the Map', async () => {
    await open();
    await press(words.requests.hideNames);
    expect(hidden()).toBeNull();
    await look('Marked');
    fireEvent.click(screen.getByRole('link', { name: '7KQ-4T3' }));
    await pass(0);
    await go('/requests');
    expect(patients()).toEqual(['7KQ-4T3']);
    isGone('Marked');
    await go('/map');
    expect(questions().at(-1)?.text).toBe('Marked');
    isGone('Marked');
  });
});

describe('the answers', () => {
  it('of an older search never come over a newer one, and are asked one at a time', async () => {
    const { answers: waiting, answer } = later();
    answers[SEARCH] = answer;
    await open();
    await look('First');
    await look('Second');
    await look('Third');
    // The server goes on with the first one, so nothing else is asked yet.
    expect(questions().map(({ text }) => text)).toEqual(['First']);
    waiting[0]?.(answerOf([hit('first')]));
    await pass(0);
    expect(patients()).not.toContain('Found first');
    // Nobody waits for the second one any more.
    expect(questions().map(({ text }) => text)).toEqual(['First', 'Third']);
    waiting[1]?.(answerOf([hit('third')]));
    await pass(0);
    expect(patients()).toEqual(['Found third']);
  });

  it('of another search take the older ones away at once, and the keyboard goes on', async () => {
    await open();
    await look('Found');
    const { answers: waiting, answer } = later();
    answers[SEARCH] = answer;
    typeOnly('Other');
    screen.getByRole('link', { name: 'Found one' }).focus();
    await pass(PAUSE);
    expect(patients()).toEqual([]);
    expect(main()).not.toContain(counted(1));
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
    waiting[0]?.(answerOf([hit('other')]));
    await pass(0);
    expect(patients()).toEqual(['Found other']);
    // Nor do they go when the same is asked again.
    await pass(15_000);
    expect(questions()).toHaveLength(3);
    expect(patients()).toEqual(['Found other']);
  });

  it('are asked one at a time also after clearing and on the Map', async () => {
    const { answers: waiting, answer } = later();
    answers[SEARCH] = answer;
    await open();
    await look('First');
    await press(words.search.clear);
    await look('Second');
    await go('/map');
    expect(questions().map(({ text }) => text)).toEqual(['First']);
    waiting[0]?.(answerOf([hit('first')]));
    await pass(0);
    expect(questions().map(({ text }) => text)).toEqual(['First', 'Second']);
    waiting[1]?.(answerOf([hit('second')]));
    await pass(0);
    expect(patients()).toEqual(['Found second']);
  });

  it('of another part say the newest number, also when the renewal fails', async () => {
    const all = hits(120);
    answers[SEARCH] = serves(all);
    await open();
    await look('Found');
    answers[SEARCH] = (body, request) =>
      (body as Question).after
        ? serves([hit('new'), ...all])(body, request)
        : unreachable(body, request);
    await press(words.requests.more);
    expect(main()).toContain(counted(121));
    expect(patients()).toHaveLength(100);
  });

  it('of somebody else don’t wait for a question of whoever was here before', async () => {
    const { answer } = later();
    answers[SEARCH] = answer;
    await open();
    await look('First');
    answers['GET session'] = session({ email: 'lou@clinic.example' });
    await comeBack();
    await go('/requests');
    answers[SEARCH] = finds(hit('second'));
    await look('Second');
    expect(patients()).toEqual(['Found second']);
  });

  it('that don’t come within 20 seconds let the next question go', async () => {
    vi.spyOn(AbortSignal, 'timeout').mockImplementation((time) => {
      const over = new AbortController();
      setTimeout(() => {
        over.abort(new DOMException('Too long', 'TimeoutError'));
      }, time);
      return over.signal;
    });
    const never: Answer = (_, request) =>
      new Promise((_resolve, reject) => {
        request.signal.addEventListener('abort', () => {
          reject(new DOMException('Too long', 'TimeoutError'));
        });
      });
    answers[SEARCH] = never;
    await open();
    await look('First');
    await pass(10_000);
    // Its own time begins when it is sent.
    await look('Second');
    await pass(9_600);
    expect(main()).toContain(words.search.searching);
    expect(questions()).toHaveLength(1);
    await pass(200);
    expect(questions().map(({ text }) => text)).toEqual(['First', 'Second']);
    await pass(19_000);
    expect(main()).toContain(words.search.searching);
    await pass(1_000);
    expect(main()).not.toContain(words.search.searching);
    expect(screen.getByRole('alert').textContent).toContain(words.requests.failed);
    answers[SEARCH] = finds(hit('second'));
    await press(words.directory.again);
    expect(patients()).toEqual(['Found second']);
  });

  it('are asked for once more when the server is busy, and only once', async () => {
    answers[SEARCH] = problem(503, 'temporarily-unavailable');
    await open();
    await look('Found');
    expect(questions()).toHaveLength(1);
    expect(main()).toContain(words.search.searching);
    await pass(1000);
    expect(questions()).toHaveLength(2);
    expect(screen.getByRole('alert').textContent).toContain(words.requests.failed);
    await press(words.directory.again);
    answers[SEARCH] = finds(hit('one'));
    await pass(1000);
    expect(patients()).toEqual(['Found one']);
  });

  it('of several parts are renewed by one question', async () => {
    answers[SEARCH] = serves(hits(120));
    await open();
    await look('Found');
    await press(words.requests.more);
    expect(patients()).toHaveLength(100);
    await pass(15_000);
    expect(questions().map(({ rows }) => rows)).toEqual([50, 50, 100]);
    expect(patients()).toHaveLength(100);
    expect(said()).not.toContain(words.requests.renewed);
  });

  it('are renewed when another part says that the number changed', async () => {
    const all = hits(120);
    answers[SEARCH] = serves(all);
    await open();
    await look('Found');
    answers[SEARCH] = serves([hit('new'), ...all]);
    await press(words.requests.more);
    await pass(0);
    // At once, and not only after the usual time.
    expect(questions().map(({ rows }) => rows)).toEqual([50, 50, 100]);
    expect(patients()[0]).toBe('Found new');
    expect(main()).toContain(counted(121));
    expect(patients()).toHaveLength(100);
    expect(document.activeElement?.textContent).toBe('Found row50');
  });

  it('that don’t come take the older ones away, and can be asked for again', async () => {
    await open();
    await look('Found');
    answers[SEARCH] = unreachable;
    await look('Other');
    expect(patients()).toEqual([]);
    expect(screen.getByRole('alert').textContent).toContain(words.requests.failed);
    expect(main()).not.toContain(counted(1));
    answers[SEARCH] = finds(hit('other'));
    await press(words.directory.again);
    expect(patients()).toEqual(['Found other']);
    expect(main()).toContain(counted(1));
  });

  it('go on where they ended', async () => {
    const next = after('one');
    answers[SEARCH] = (body) =>
      (body as Question).after
        ? answerOf([hit('two')], { count: 2 })
        : answerOf([hit('one')], { count: 2, next });
    await open();
    await look('Found');
    expect(main()).toContain(counted(2));
    await press(words.requests.more);
    expect(questions().at(-1)?.after).toEqual(next);
    expect(patients()).toEqual(['Found one', 'Found two']);
    expect(document.activeElement?.textContent).toBe('Found two');
    expect(screen.queryByRole('button', { name: words.requests.more })).toBeNull();
  });

  it('are renewed without moving the keyboard', async () => {
    answers[SEARCH] = finds(hit('one'), hit('two'));
    await open();
    await look('Found');
    screen.getByRole('link', { name: 'Found two' }).focus();
    answers[SEARCH] = finds(hit('new'), hit('one'), hit('two', { status: 'OPENED' }));
    await pass(15_000);
    expect(patients()).toEqual(['Found new', 'Found one', 'Found two']);
    expect(document.activeElement?.textContent).toBe('Found two');
    expect(main()).toContain(counted(3));
  });

  it('that are renewed don’t take the keyboard out of the field', async () => {
    await open();
    box().focus();
    await look('Found');
    answers[SEARCH] = finds(hit('two'));
    await pass(15_000);
    expect(patients()).toEqual(['Found two']);
    expect(document.activeElement).toBe(box());
    // The number is the same, so it says that something changed.
    expect(said()).toContain(words.requests.renewed);
  });

  it('that are renewed wait while a pointer moves over them', async () => {
    await open();
    await look('Found');
    answers[SEARCH] = finds(hit('two'));
    await pass(14_900);
    fireEvent(
      screen.getByRole('link', { name: 'Found one' }),
      new Event('pointermove', { bubbles: true }),
    );
    await pass(200);
    expect(patients()).toEqual(['Found one']);
    await pass(1200);
    expect(patients()).toEqual(['Found two']);
  });

  it('stay when a renewal fails, and the page says so', async () => {
    await open();
    await look('Found');
    answers[SEARCH] = unreachable;
    await pass(15_000);
    expect(patients()).toEqual(['Found one']);
    expect(screen.getByText(words.requests.old)).toBeTruthy();
  });

  it('are gone when the practice was suspended', async () => {
    await open();
    await look('Found');
    answers[SEARCH] = problem(403, 'practice-suspended');
    await pass(15_000);
    expect(patients()).toEqual([]);
  });
});

describe('the statuses', () => {
  it('can be chosen without words, and stay visible', async () => {
    await open();
    await openStatuses();
    await tick(words.request.status.CLOSED);
    await tick(words.request.status.SENT);
    expect(questions().at(-1)).toEqual({ text: '', statuses: ['CLOSED', 'SENT'], rows: 50 });
    const details = document.querySelector('details');
    if (details) {
      details.open = false;
      fireEvent(details, new Event('toggle'));
    }
    await pass(0);
    // In the order in which a Request gets them.
    expect(main()).toContain(
      words.search.chosen.replace(
        '{{statuses}}',
        `${words.request.status.SENT}, ${words.request.status.CLOSED}`,
      ),
    );
    await openStatuses();
    await tick(words.request.status.CLOSED);
    expect(questions().at(-1)).toEqual({ text: '', statuses: ['SENT'], rows: 50 });
  });

  it('and the words are cleared by one button, and the keyboard goes on in the field', async () => {
    await open();
    expect(screen.queryByRole('button', { name: words.search.clear })).toBeNull();
    await openStatuses();
    await tick(words.request.status.SENT);
    await look('Found');
    await press(words.search.clear);
    expect(box().value).toBe('');
    expect(document.activeElement).toBe(box());
    expect(
      screen.getByRole<HTMLInputElement>('checkbox', { name: words.request.status.SENT }).checked,
    ).toBe(false);
    expect(patients()).toEqual(['Listed']);
    const before = questions().length;
    await pass(PAUSE * 2);
    expect(questions()).toHaveLength(before);
  });
});

describe('coming back', () => {
  const onlySent = words.search.chosen.replace('{{statuses}}', words.request.status.SENT);

  it('from a Request finds the words, the statuses and the place', async () => {
    answers[SEARCH] = serves(hits(70));
    await open();
    await openStatuses();
    await tick(words.request.status.SENT);
    await look('Found');
    await press(words.requests.more);
    fireEvent.click(screen.getByRole('link', { name: 'Found row60' }));
    await pass(0);
    expect(window.location.pathname).toBe('/requests/row60');
    await go('/requests');
    expect(box().value).toBe('Found');
    expect(screen.getByText(onlySent)).toBeTruthy();
    expect(questions().at(-1)).toEqual({ text: 'Found', statuses: ['SENT'], rows: 70 });
    expect(patients()).toHaveLength(70);
    expect(document.activeElement?.textContent).toBe('Found row60');
  });

  it('to very many shows what came when the rest doesn’t', async () => {
    const all = hits(560);
    answers[SEARCH] = serves(all);
    await open();
    await look('Found');
    for (let had = 50; had < 550; had += 50) {
      await press(words.requests.more);
    }
    fireEvent.click(screen.getByRole('link', { name: 'Found row3' }));
    await pass(0);
    const before = questions().length;
    answers[SEARCH] = (body, request) =>
      (body as Question).after ? unreachable(body, request) : serves(all)(body, request);
    await go('/requests');
    expect(
      questions()
        .slice(before)
        .map(({ rows }) => rows),
    ).toEqual([500, 50]);
    expect(patients()).toHaveLength(500);
    expect(screen.getByRole('button', { name: words.requests.more })).toBeTruthy();
    expect(document.activeElement?.textContent).toBe('Found row3');
    // Drawing hundreds of rows again and again takes seconds, and more on a busy computer.
  }, 20_000);

  it('to the Map finds the same search, and clearing it brings the Map back', async () => {
    await open();
    await openStatuses();
    await tick(words.request.status.SENT);
    await look('Found');
    await go('/map');
    expect(screen.getByText(onlySent)).toBeTruthy();
    expect(questions().at(-1)).toEqual({ text: 'Found', statuses: ['SENT'], rows: 50 });
    expect(box().value).toBe('Found');
    expect(patients()).toEqual(['Found one']);
    expect(main()).toContain(words.search.onMap);
    expect(document.querySelector('[data-boat]')).toBeNull();
    await press(words.search.clear);
    expect(main()).not.toContain(words.search.onMap);
    expect(document.querySelector('[data-boat]')?.textContent).toContain('Boat');
    // And what is typed here counts for the list.
    await look('Other');
    await go('/requests');
    expect(box().value).toBe('Other');
  });

  it('to a narrow Map promises no Map', async () => {
    isWide = false;
    await open('/map');
    await look('Found');
    expect(screen.getByText(words.search.onNarrow)).toBeTruthy();
    expect(main()).not.toContain(words.search.onMap);
    await widen(true);
    expect(screen.getByText(words.search.onMap)).toBeTruthy();
    expect(patients()).toEqual(['Found one']);
  });

  it('from a search forgets which boat had the keyboard before it', async () => {
    await open('/map');
    act(() => {
      screen.getByRole('link', { name: /Boat/ }).focus();
    });
    answers[LIST] = () =>
      Response.json({
        ...{ requests: [row('boat', { patient: 'Boat' })], next: null },
        now: { mark: 'm1', askAgainSeconds: 15 },
      });
    await widen(false);
    expect(document.activeElement?.textContent).toBe('Boat');
    await look('Found');
    fireEvent.click(screen.getByRole('button', { name: words.search.clear }));
    // Before the list is there, so that it could take the keyboard.
    act(() => {
      box().blur();
    });
    await pass(0);
    expect(patients()).toEqual(['Boat']);
    expect(document.activeElement?.textContent).not.toBe('Boat');
  });

  it('after signing out finds nothing', async () => {
    answers['DELETE session'] = () => new Response(null, { status: 204 });
    await open();
    await look('Found');
    await go('/');
    await press('Sign out');
    expect(asked.map(({ what }) => what)).toContain('DELETE session');
    answers['GET session'] = session();
    cleanup();
    await open();
    expect(box().value).toBe('');
    expect(patients()).toEqual(['Listed']);
  });

  it('after a session that ended by itself finds nothing', async () => {
    await open();
    await look('Found');
    answers['GET session'] = problem(401, 'not-signed-in');
    await comeBack();
    expect(screen.queryByRole('textbox', { name: words.search.label })).toBeNull();
    answers['GET session'] = session();
    cleanup();
    await open();
    expect(box().value).toBe('');
  });

  it.each([
    ['somebody else', { email: 'lou@clinic.example' }],
    ['the same person in another practice', { practice: PRACTICE.replace(/a$/, 'b') }],
  ])('as %s finds nothing', async (_, more) => {
    await open();
    await look('Found');
    answers['GET session'] = session(more);
    for (const [what, answer] of Object.entries(answers)) {
      answers[what.replace(PRACTICE, PRACTICE.replace(/a$/, 'b'))] = answer;
    }
    await comeBack();
    await go('/requests');
    expect(box().value).toBe('');
    // Nor does the first one, later.
    answers['GET session'] = session();
    await comeBack();
    await go('/requests');
    expect(box().value).toBe('');
  });
});
