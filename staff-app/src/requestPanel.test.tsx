import {
  act,
  cleanup,
  createEvent,
  fireEvent,
  render,
  screen,
  within,
} from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { forgetMap, keptPanel, keptSlots } from './features/map/keptMap';
import { forgetNotes } from './features/requests/keptNote';
import { forgetSearch } from './features/requests/keptSearch';
import './i18n';
import words from './i18n/en-AU.json';
import { isPlainPress } from './shared/plainPress';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  EMAIL,
  ENTRY,
  json,
  LIST,
  map,
  mark,
  MARK,
  ON_MAP,
  OPEN_ONE,
  overview,
  PATIENT,
  PRACTICE,
  problem,
  requestIn,
  rowOf,
  saved,
  session,
  WORDS_ABOUT_PATIENT,
  type Answer,
} from './testing/inventedRequests';

/** A Request, or an Old Practice, beside the Map (Story 8.3). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const P = `practices/${PRACTICE}`;
const OPEN_TWO = `POST ${P}/requests/two/open`;
const BAY = { ...requestIn('sent').oldPractice, id: 'bay', name: 'Bay Clinic' };
const FINISHED = words.map.panel.finished;
let answers: Record<string, Answer>;
let asked: { what: string; body: Record<string, unknown> }[];
let width: number;
let widths: Set<() => void>;

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const times = (what: string) => asked.filter((one) => one.what === what).length;
/** The openings that the server would record: it counts each ID once. */
const openings = (what = OPEN_ONE) => [
  ...new Set(asked.filter((one) => one.what === what).map(({ body }) => body.page)),
];
const panel = () => document.querySelector<HTMLElement>('[data-panel]');
const inPanel = () => within(screen.getByRole('region'));
const title = () => panel()?.querySelector('h2')?.textContent;
const focused = () => document.activeElement?.textContent;
const boat = (id: string) => document.querySelector<HTMLElement>(`[data-boat="${id}"] a`);
const island = () => document.getElementById('island-harbour');
const button = (name: string) =>
  [...document.querySelectorAll('button')].find(
    (one) => !one.closest('[hidden]') && one.textContent === name,
  );
const link = (name: string) =>
  [...document.querySelectorAll('a')].find((one) => one.textContent === name);
const note = () => screen.getByLabelText<HTMLTextAreaElement>(words.note.box);
/** A person who presses a button or a link has it focused. */
async function press(what: HTMLElement | null | undefined) {
  if (!what) {
    throw new Error('It is not there');
  }
  what.focus();
  fireEvent.click(what);
  await pass();
}
async function key(name: string, more: object = {}) {
  fireEvent.keyDown(document.activeElement ?? document.body, { key: name, ...more });
  await pass();
}
async function open(address = '/map') {
  window.history.replaceState(null, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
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
/** The tab is hidden, or seen again. */
async function look(isSeen: boolean) {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(isSeen ? 'visible' : 'hidden');
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await pass();
}
const NO_ANSWER: Answer = () => Promise.reject(new TypeError('Invented'));
/** The server has something else now. */
function change(name: string, ...rows: object[]) {
  answers[MARK] = mark(name);
  answers[ON_MAP] = map(name, ...rows);
}
const two = (more: object = {}) =>
  requestIn('sent', { id: 'two', reference: '2ND-XXX', patient: 'Wombat Other', ...more });

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  forgetNotes();
  forgetSearch();
  forgetMap();
  asked = [];
  width = 1366;
  widths = new Set();
  answers = answersIn('sent');
  vi.stubGlobal('matchMedia', (query: string) => ({
    get matches() {
      return width >= Number(/\(min-width: ([\d.]+)em\)/.exec(query)?.[1]) * 16;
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
  Element.prototype.animate = (() => ({ playState: 'running', cancel: vi.fn() })) as never;
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const body = request.method === 'GET' ? {} : ((await request.clone().json()) as object);
    asked.push({ what, body: { ...body } });
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer(request);
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('a boat', () => {
  it('opens its Request beside the Map, and Escape goes back to it', async () => {
    await open();
    expect(boat('one')?.getAttribute('aria-current')).toBeNull();
    await press(boat('one'));
    expect(window.location.pathname).toBe('/map/one');
    expect(title()).toBe('7KQ-4TX');
    expect(focused()).toBe('7KQ-4TX');
    expect(inPanel().getByText(PATIENT)).toBeTruthy();
    expect(boat('one')?.getAttribute('aria-current')).toBe('true');
    // Neither the address nor the title of the tab says who it is.
    expect(document.title).toBe('Map - FilesAcross');

    await key('Escape');
    expect(panel()).toBeNull();
    expect(window.location.pathname).toBe('/map');
    expect(document.activeElement).toBe(boat('one'));
    await press(boat('one'));
    await press(button('Close'));
    expect(document.activeElement).toBe(boat('one'));
  });

  it('is not in the way of a press for another tab', async () => {
    await open();
    boat('one')?.focus();
    const event = new MouseEvent('click', { bubbles: true, cancelable: true, metaKey: true });
    event.preventDefault();
    act(() => {
      boat('one')?.dispatchEvent(event);
    });
    await pass();
    expect(panel()).toBeNull();
  });

  it('gives way to another one, also when the answer about the first comes late', async () => {
    let late: (response: Response) => void = () => undefined;
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_ONE] = () =>
      new Promise((resolve) => {
        late = resolve;
      });
    answers[OPEN_TWO] = json(two());
    await open();
    await press(boat('one'));
    expect(title()).toBe('7KQ-4TX');
    await press(boat('two'));
    expect(title()).toBe('2ND-XXX');
    late(Response.json(requestIn('sent')));
    await pass();
    expect(panel()?.textContent).toContain('Wombat Other');
    expect(panel()?.textContent).not.toContain(PATIENT);
    await key('Escape');
    expect(document.activeElement).toBe(boat('two'));
  });

  it('leaves the keyboard at the beginning when the address was opened', async () => {
    await open('/map/one');
    expect(title()).toBe('7KQ-4TX');
    expect(document.activeElement?.tagName).toBe('H1');
    // From there, one key of nobody closes it.
    await key('Escape');
    expect(title()).toBe('7KQ-4TX');
    act(() => {
      (document.activeElement as HTMLElement).blur();
    });
    await key('Escape');
    expect(panel()).toBeNull();
    expect(document.activeElement).toBe(boat('one'));
  });

  it('keeps what was typed at the first Escape', async () => {
    await open();
    await press(boat('one'));
    note().focus();
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    await key('Escape', { isComposing: true });
    expect(document.activeElement).toBe(note());
    await key('Escape');
    expect(focused()).toBe('7KQ-4TX');
    expect(note().value).toBe('Half a note');
    await key('Escape');
    expect(panel()).toBeNull();
    // As on the page of the Request, it is there again.
    await press(boat('one'));
    expect(note().value).toBe('Half a note');
  });

  it('goes to the first Escape from a list to choose from, too', async () => {
    await open();
    await press(boat('one'));
    await press(button(words.stop.close));
    screen.getByLabelText(words.stop.reason).focus();
    await key('Escape');
    expect(focused()).toBe('7KQ-4TX');
    expect(screen.getByLabelText(words.stop.reason)).toBeTruthy();
  });
});

describe('an action', () => {
  it.each([false, true])('is on the Map at once, also while it is stopped (%s)', async (stops) => {
    await open();
    if (stops) {
      await press(button('Stop updating by itself'));
    }
    await press(boat('one'));
    await press(button(words.stop.withdraw));
    answers[`POST ${P}/requests/one/withdraw`] = saved;
    answers[OPEN_ONE] = json({ ...requestIn('finished'), closedReason: 'WITHDRAWN' });
    change('m2', rowOf(two()));
    await press(button(words.stop.withdrawNow));
    // Without a second going by.
    expect(boat('one')).toBeNull();
    expect(boat('two')).toBeTruthy();
    expect(focused()).toBe(words.stop.doneSent.withdraw);
    expect(panel()?.textContent).toContain(FINISHED);
    expect(openings()).toHaveLength(1);
    // It stays, because it says what is still to do. Then its island has the keyboard.
    await pass(60_000);
    expect(title()).toBe('7KQ-4TX');
    await key('Escape');
    expect(document.activeElement).toBe(island());
  });

  it('goes to the own island when the other one is gone as well', async () => {
    await open();
    await press(boat('one'));
    change('m2');
    answers[OPEN_ONE] = json(requestIn('finished'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(FINISHED);
    await press(button('Close'));
    expect(document.activeElement?.id).toBe('own-island');
  });
});

describe('a colleague', () => {
  it('changes the panel within 15 seconds, and takes nothing away', async () => {
    await open();
    await press(boat('one'));
    await press(button(words.stop.close));
    note().focus();
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    const before = times(OPEN_ONE);
    change('m2', rowOf(requestIn('locked')));
    answers[OPEN_ONE] = json(requestIn('locked'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.linkLock.title);
    expect(times(OPEN_ONE)).toBe(before + 1);
    expect(note().value).toBe('Half a note');
    expect(document.activeElement).toBe(note());
    expect(screen.getByLabelText(words.stop.reason)).toBeTruthy();
    // The same answer again is no reason to ask.
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(before + 1);
  });

  it('changes nothing while updates are stopped, until somebody checks', async () => {
    await open();
    await press(button('Stop updating by itself'));
    await press(boat('one'));
    change('m2', rowOf(requestIn('locked')));
    answers[OPEN_ONE] = json(requestIn('locked'));
    await pass(60_000);
    expect(panel()?.textContent).not.toContain(words.linkLock.title);
    await press(button('Check now'));
    expect(panel()?.textContent).toContain(words.linkLock.title);
  });

  it('is not missed when the Map was newer than the Request at first', async () => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('asksForHelp')));
    let isFirst = true;
    answers[OPEN_ONE] = () => {
      const now = isFirst ? 'sent' : 'asksForHelp';
      isFirst = false;
      return Response.json(requestIn(now));
    };
    await open('/map/one');
    await pass();
    expect(times(OPEN_ONE)).toBe(2);
    expect(panel()?.textContent).toContain(words.answer.title);
  });

  it('says that the form is signed, also when the Map knew it first', async () => {
    answers = answersIn('toSign');
    await open();
    await press(boat('one'));
    // Whoever waits there goes on at what follows. The form itself never says it here.
    button(words.signing.show.TABLET)?.focus();
    change('m2', rowOf(requestIn('toSend')));
    answers[OPEN_ONE] = json(requestIn('toSend'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.signedForm.news);
    expect(focused()).toBe(words.signedForm.save);
  });

  it('says nothing about a signature that was there before', async () => {
    answers = answersIn('toSend');
    await open();
    await press(boat('one'));
    change('m2', rowOf(requestIn('sent')));
    answers[OPEN_ONE] = json(requestIn('sent'));
    await pass(15_000);
    expect(panel()?.textContent).not.toContain(words.signedForm.news);
  });

  it('leaves the keyboard at the heading when what had it is gone', async () => {
    answers = answersIn('locked');
    await open();
    await press(boat('one'));
    button(words.linkLock.unlock)?.focus();
    change('m2', rowOf(requestIn('sent')));
    answers[OPEN_ONE] = json(requestIn('sent'));
    await pass(15_000);
    expect(button(words.linkLock.unlock)).toBeUndefined();
    expect(focused()).toBe('7KQ-4TX');
  });

  it('says what became of the files in the panel as on the page', async () => {
    const files = {
      checked: { sentAt: '2026-12-24T01:00:00Z', questions: 1, told: 'NOT_TOLD' },
      status: 'BEING_CHECKED',
    };
    answers[OPEN_ONE] = json(requestIn('sent', files));
    await open();
    await press(boat('one'));
    const heading = inPanel().getByRole('heading', { name: words.files.title });
    const said = heading.parentElement?.textContent;
    expect(said).toContain('must answer a question about 1 file. We couldn');
    cleanup();
    await open('/requests/one');
    expect(
      screen.getByRole('heading', { name: words.files.title }).parentElement?.textContent,
    ).toBe(said);
  });

  it('keeps earlier entries of the History, and says when the server is away', async () => {
    const entry = (id: string) => ({
      ...{ id, event: 'SIGNING_PACK_CHANGED', at: '2026-12-19T13:30:00Z', changed: [] },
      actor: 'PERSON',
    });
    answers[`POST ${P}/requests/one/history`] = json({
      history: [entry('old')],
      moreHistory: false,
    });
    await open();
    await press(boat('one'));
    await press(button(words.history.more));
    expect(document.activeElement?.id).toBe('old');
    change('m2', rowOf(requestIn('locked')));
    answers[OPEN_ONE] = () => Promise.reject(new TypeError('Invented'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.requests.old);
    expect(panel()?.textContent).toContain(PATIENT);
    const [event] = requestIn('locked').history;
    answers[OPEN_ONE] = json({ ...requestIn('locked'), history: [entry('new'), event] });
    // Later than usual, because the server was away.
    await pass(30_000);
    expect(panel()?.textContent).not.toContain(words.requests.old);
    expect(document.getElementById('new')).toBeTruthy();
    expect(document.activeElement?.id).toBe('old');
  });
});

describe('"Viewed by"', () => {
  it('has one entry however often it is loaded, and another one after it was closed', async () => {
    await open();
    await press(boat('one'));
    for (let round = 0; round < 10; round++) {
      const now = round % 2 ? 'sent' : 'locked';
      change(`round ${String(round)}`, rowOf(requestIn(now)));
      answers[OPEN_ONE] = json(requestIn(now));
      await pass(15_000);
    }
    expect(times(OPEN_ONE)).toBe(11);
    expect(openings()).toHaveLength(1);
    // Its own page is the same opening.
    await press(link('Open its own page'));
    expect(window.location.pathname).toBe('/requests/one');
    expect(openings()).toHaveLength(1);
    await press(link('Map'));
    expect(window.location.pathname).toBe('/map/one');
    expect(openings()).toHaveLength(1);
    await press(button('Close'));
    await press(boat('one'));
    expect(openings()).toHaveLength(2);
    // An island isn't a Request.
    await press(link('All open Requests to Harbour Medical'));
    expect(openings()).toHaveLength(2);
  });

  it('says it with the words of the page when somebody opened too many', async () => {
    answers[OPEN_ONE] = problem(429, 'opening-limit', { nextAt: '2026-12-24T01:00:00Z' });
    await open('/requests/one');
    const said = screen.getAllByRole('alert').map((one) => one.textContent);
    cleanup();
    await open('/map/one');
    expect(
      inPanel()
        .getAllByRole('alert')
        .map((one) => one.textContent),
    ).toEqual(said);
    expect(said.join('')).not.toBe('');
  });
});

describe('an address', () => {
  it('of a finished one shows it, and says that it is not on the Map', async () => {
    answers = answersIn('finished');
    await open('/map/one');
    expect(panel()?.textContent).toContain(PATIENT);
    expect(panel()?.textContent).toContain(FINISHED);
  });

  it('of one that is unknown here says what the page says', async () => {
    answers[OPEN_ONE] = problem(404, 'not-found');
    await open('/map/one');
    expect(panel()?.textContent).toContain(words.requests['not-found']);
    expect(title()).toBe('7KQ-4TX');
    expect(boat('one')).toBeTruthy();
  });

  it('shows nothing any more once the practice is suspended', async () => {
    await open('/map/one');
    answers[MARK] = problem(403, 'practice-suspended');
    answers['GET session'] = session({ suspended: true });
    await pass(15_000);
    expect(document.body.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
    expect(panel()).toBeNull();
  });

  it('takes away what the server refuses, also when the session stays', async () => {
    await open('/map/one');
    answers[MARK] = problem(403, 'practice-suspended');
    answers[OPEN_ONE] = problem(403, 'practice-suspended');
    await pass(15_000);
    expect(document.body.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
  });
});

describe('a window that gets narrow', () => {
  it('has only the panel, loses nothing, and then the list', async () => {
    answers[LIST] = json({
      requests: [{ ...rowOf(requestIn('sent')), since: '2026-12-20T13:30:00Z', days: 4 }],
      next: null,
      now: { mark: 'm1', askAgainSeconds: 15 },
    });
    await open();
    await press(boat('one'));
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    await press(button(words.stop.close));
    const own = panel();
    note().focus();
    await resizeTo(700);
    expect(boat('one')).toBeNull();
    expect(times(LIST)).toBe(0);
    expect(panel()).toBe(own);
    expect(document.activeElement).toBe(note());
    expect(note().value).toBe('Half a note');
    expect(screen.getByLabelText(words.stop.reason)).toBeTruthy();
    await resizeTo(1366);
    expect(panel()).toBe(own);
    await resizeTo(700);
    await press(button('Close'));
    expect(times(LIST)).toBe(1);
    expect(document.activeElement?.id).toBe('one');
    expect(document.activeElement?.closest('[data-request]')).toBeTruthy();
  });

  it('keeps the panel during a search, without an island', async () => {
    answers[`POST ${P}/requests/search`] = json({
      ...{ found: [], count: 0, tooShort: false, tooLong: false, tooMany: false },
      ...{ next: null, askAgainSeconds: 15 },
    });
    await open();
    await press(boat('one'));
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    const own = panel();
    fireEvent.change(screen.getByLabelText(words.search.label), { target: { value: 'wom' } });
    await pass(1000);
    expect(boat('one')).toBeNull();
    expect(panel()).toBe(own);
    expect(note().value).toBe('Half a note');
    expect(link('All open Requests to Harbour Medical')).toBeUndefined();
  });
});

describe('an island', () => {
  const four = [
    rowOf(requestIn('toSend')),
    rowOf(two({ id: 'two' })),
    rowOf(two({ id: 'three', patient: 'Third Other', status: 'BEING_CHECKED' })),
    rowOf(two({ id: 'four', patient: 'Fourth Other', status: 'RECEIVED' })),
  ];
  const other = rowOf(two({ id: 'five', patient: 'Fifth Other', oldPractice: BAY }));
  const listed = () =>
    within(inPanel().getByRole('list'))
      .getAllByRole('link')
      .map((one) => one.textContent);

  it('lists every open Request to it, wherever its boat is', async () => {
    answers[ON_MAP] = map('m1', ...four, other);
    answers[OPEN_TWO] = json(two());
    await open();
    expect(island()?.textContent).toBe('Harbour Medical, 4 open Requests');
    expect(island()?.getAttribute('draggable')).toBe('false');
    await press(island());
    expect(window.location.pathname).toBe('/map/old-practice/harbour');
    expect(focused()).toBe('Harbour Medical');
    expect(listed()).toEqual([
      `${PATIENT}, Harbour Medical, Ready to send`,
      'Wombat Other, Harbour Medical, Sent',
      'Third Other, Harbour Medical, Being checked',
      'Fourth Other, Harbour Medical, Received',
    ]);
    expect(panel()?.textContent).toContain('(02) 5550 1234');
    await key('Escape');
    expect(document.activeElement).toBe(island());

    await press(island());
    await press(inPanel().getByRole('link', { name: /^Wombat/ }));
    expect(title()).toBe('2ND-XXX');
    expect(focused()).toBe('2ND-XXX');
    await key('Escape');
    expect(document.activeElement).toBe(boat('two'));
  });

  it('starts a new Request with it chosen, and the form leads back', async () => {
    await open();
    await press(island());
    await press(link('Request records from this practice'));
    expect(window.location.pathname).toBe('/prepare');
    expect(screen.getByRole('main').textContent).toContain('Harbour Medical');
    expect(link('Map')?.getAttribute('href')).toBe('/map/old-practice/harbour');
    await press(link('Map'));
    expect(title()).toBe('Harbour Medical');
  });

  it('starts none while new Requests are stopped, or when it was not accepted', async () => {
    answers['GET session'] = session({ newRequestsStopped: true });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain('(02) 5550 1234');
    expect(link('Request records from this practice')).toBeUndefined();
    cleanup();
    answers['GET session'] = session();
    answers[ENTRY] = overview({ rejected: true });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain(words.requests.entryRejected);
    expect(link('Request records from this practice')).toBeUndefined();
  });

  it('starts it with the entry that stayed when there were two', async () => {
    answers[ENTRY] = overview({ sameAs: 'bay' }, { staying: BAY });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain('A new Request goes to Bay Clinic, Nowra, NSW.');
    await press(link('Request records from this practice'));
    expect(screen.getByRole('main').textContent).toContain('Bay Clinic');
  });

  it('keeps its Requests when the practice cannot be loaded, and tries again', async () => {
    answers[ENTRY] = () => Promise.reject(new TypeError('Invented'));
    await open('/map/old-practice/harbour');
    expect(listed()).toHaveLength(1);
    expect(panel()?.textContent).toContain(words.map.island.failed);
    answers[ENTRY] = overview();
    await press(button('Try again'));
    expect(link('Request records from this practice')).toBeTruthy();
    expect(focused()).toBe('Harbour Medical');
  });

  it('says it when the last Request goes, and stays', async () => {
    await open();
    await press(island());
    change('m2');
    await pass(15_000);
    expect(title()).toBe('Harbour Medical');
    expect(panel()?.textContent).toContain(words.map.island.none);
    await key('Escape');
    expect(document.activeElement?.id).toBe('own-island');
  });

  it('has References while names are hidden', async () => {
    localStorage.setItem('hide-names', 'yes');
    await open('/map/old-practice/harbour');
    expect(listed()).toEqual(['7KQ-4TX, Harbour Medical, Sent']);
    expect(document.body.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
  });
});

describe('a longer step', () => {
  it('leads back to the same panel, and the islands stay where they were', async () => {
    const early = rowOf(two({ oldPractice: BAY }));
    await open();
    // A new one that comes first by its name, and takes the next place.
    change('m2', rowOf(requestIn('sent')), early);
    await pass(15_000);
    const places = () =>
      ['harbour', 'bay'].map(
        (id) => document.getElementById(`island-${id}`)?.closest('li')?.style.gridColumn,
      );
    expect(places()).toEqual(['1', '3']);
    await press(boat('one'));
    answers[`POST ${P}/signing-packs/pack/open`] = problem(404, 'not-found');
    await press(link(words.requests.toForm));
    expect(window.location.pathname).toBe('/prepare/pack');
    const back = link('Map');
    expect(back?.getAttribute('href')).toBe('/map/one');
    await press(back);
    expect(title()).toBe('7KQ-4TX');
    expect(places()).toEqual(['1', '3']);
    // Not after another page.
    await press(link(words.security.toHome));
    await press(link(words.requests.start));
    expect(link('Map')?.getAttribute('href')).toBe('/map');
  });
});

describe('while names are hidden', () => {
  it('shows the details for one opening, and keeps what was typed', async () => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_TWO] = json(two());
    await open();
    await press(boat('one'));
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    note().focus();
    // Somebody comes to the desk.
    fireEvent.click(button('Hide names') ?? document.body);
    await pass();
    expect(panel()?.querySelector('[hidden]')).toBeTruthy();
    expect(panel()?.contains(document.activeElement)).toBe(true);
    expect(focused()).toBe('7KQ-4TX');
    expect(button(words.note.save)).toBeUndefined();
    await press(button('Show details'));
    expect(button('Show details')?.getAttribute('aria-pressed')).toBe('true');
    expect(note().value).toBe('Half a note');
    expect(note().closest('[hidden]')).toBeNull();
    // Another one begins without them.
    await press(boat('two'));
    expect(panel()?.textContent).not.toContain('Wombat');
    expect(button('Show details')?.getAttribute('aria-pressed')).toBe('false');
    await press(button('Show details'));
    expect(panel()?.textContent).toContain('Wombat');
    await press(button('Hide names'));
    await press(button('Hide names'));
    expect(button('Show details')?.getAttribute('aria-pressed')).toBe('false');
  });

  it('asks about the Reference before it ends one', async () => {
    localStorage.setItem('hide-names', 'yes');
    await open('/map/one');
    await press(button(words.stop.withdraw));
    expect(panel()?.textContent).toContain('Harbour Medical, 7KQ-4TX');
    expect(document.body.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
  });

  it('shows them from a reason, and from what is missing, and goes there', async () => {
    localStorage.setItem('hide-names', 'yes');
    answers = answersIn('asksForHelp');
    await open('/map/one');
    const inPlace = [...document.querySelectorAll('dd button')].find(
      (one) => one.textContent === 'Show details',
    );
    await press(inPlace as HTMLElement);
    expect(focused()).toBe('Asked twice for Quokka');
    cleanup();
    answers = answersIn('notChecked');
    await open('/map/one');
    await press(button(words.missing.toPatientCheck));
    expect(focused()).toBe(words.patientCheck.title);
    expect(document.activeElement?.closest('[hidden]')).toBeNull();
  });
});

describe('dropping', () => {
  /** What somebody drags, as a browser says it. */
  async function drag(target: Element | null, ...types: string[]) {
    const events = ['dragover', 'drop'].map((name) => {
      const event = new Event(name, { bubbles: true, cancelable: true });
      return Object.assign(event, { dataTransfer: { types, dropEffect: 'copy' } });
    });
    for (const event of events) {
      target?.dispatchEvent(event);
    }
    await pass();
    return events.map((event) => event.defaultPrevented);
  }

  it('does nothing on the Map, except with words over a text field', async () => {
    await open('/map/one');
    const refused = [true, true];
    const sea = document.getElementById('map-of-requests');
    expect(await drag(sea, 'Files')).toEqual(refused);
    expect(await drag(boat('one'), 'text/uri-list', 'text/plain')).toEqual(refused);
    expect(await drag(sea, 'text/plain')).toEqual(refused);
    expect(await drag(panel(), 'text/plain')).toEqual(refused);
    expect(await drag(note(), 'Files', 'text/plain')).toEqual(refused);
    expect(await drag(note(), 'text/uri-list', 'text/plain')).toEqual(refused);
    expect(await drag(note(), 'text/plain')).toEqual([false, false]);
    expect(window.location.pathname).toBe('/map/one');
    // Elsewhere the browser does what it does.
    await press(link('All requests'));
    expect(await drag(document.body, 'Files')).toEqual([false, false]);
  });
});

describe('what the Map shows', () => {
  const other = { ...rowOf(requestIn('sent')).oldPractice, suburb: 'Bomaderry' };
  const CHANGES = [
    ['about to leave', { aboutToLeave: true }],
    ['locked', { locked: true }],
    ['on hold', { onHold: true }],
    ['that it needs somebody', { needsAction: true }],
    ['the name', { patient: 'Quokka Inventedson-Reed' }],
    ['the suburb', { oldPractice: other }],
  ] as const;

  it.each(CHANGES)('%s loads the Request once more', async (_, more) => {
    await open();
    await press(boat('one'));
    expect(times(OPEN_ONE)).toBe(1);
    change('m2', rowOf(requestIn('sent'), more));
    await pass(15_000);
    expect(times(OPEN_ONE)).toBe(2);
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(2);
    expect(openings()).toHaveLength(1);
  });

  it.each(CHANGES)('%s, also when it was newer from the beginning', async (_, more) => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent'), more));
    await open('/map/one');
    await pass();
    expect(times(OPEN_ONE)).toBe(2);
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(2);
  });

  it('is no reason to load it again after an own action', async () => {
    answers = answersIn('locked');
    await open();
    await press(boat('one'));
    answers[`POST ${P}/requests/one/unlock`] = saved;
    change('m2', rowOf(requestIn('sent')));
    answers[OPEN_ONE] = json(requestIn('sent'));
    await press(button(words.linkLock.unlock));
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(2);
    expect(panel()?.textContent).toContain(words.linkLock.done);
  });
});

describe('without an answer', () => {
  it('after an own action only that says so', async () => {
    await open();
    await press(boat('one'));
    await press(button(words.stop.withdraw));
    answers[`POST ${P}/requests/one/withdraw`] = saved;
    answers[OPEN_ONE] = NO_ANSWER;
    change('m2');
    await press(button(words.stop.withdrawNow));
    await pass(1000);
    expect(panel()?.textContent).toContain(words.stop.notLoaded);
    expect(panel()?.textContent).not.toContain(words.requests.old);
  });

  it('stays old when an own action fails to load it, and goes on trying', async () => {
    await open();
    await press(boat('one'));
    answers[OPEN_ONE] = NO_ANSWER;
    change('m2', rowOf(requestIn('locked')));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.requests.old);
    await press(button(words.stop.withdraw));
    answers[`POST ${P}/requests/one/withdraw`] = saved;
    await press(button(words.stop.withdrawNow));
    expect(panel()?.textContent).toContain(words.requests.old);
    expect(button(words.stop.again)).toBeTruthy();
    const before = times(OPEN_ONE);
    await pass(61_000);
    expect(times(OPEN_ONE)).toBeGreaterThan(before);
    answers[OPEN_ONE] = json({ ...requestIn('finished'), closedReason: 'WITHDRAWN' });
    await pass(61_000);
    expect(panel()?.textContent).not.toContain(words.requests.old);
  });

  it('waits longer each time, and not while it is stopped or nobody looks', async () => {
    await open();
    await press(boat('one'));
    answers[OPEN_ONE] = NO_ANSWER;
    change('m2', rowOf(requestIn('locked')));
    await pass(15_000);
    expect(times(OPEN_ONE)).toBe(2);
    await pass(23_000);
    expect(times(OPEN_ONE)).toBe(2);
    await pass(8000);
    expect(times(OPEN_ONE)).toBe(3);
    await pass(47_000);
    expect(times(OPEN_ONE)).toBe(3);
    await look(false);
    await pass(120_000);
    expect(times(OPEN_ONE)).toBe(3);
    await look(true);
    expect(times(OPEN_ONE)).toBe(4);
    await press(button('Stop updating by itself'));
    await pass(300_000);
    expect(times(OPEN_ONE)).toBe(4);
    expect(panel()?.textContent).toContain(words.requests.oldPaused);
    await press(button('Check now'));
    expect(times(OPEN_ONE)).toBe(5);
  });
});

describe('without a Map', () => {
  const begin = {
    'in a narrow window': async () => {
      await open();
      await press(boat('one'));
      await resizeTo(700);
    },
    'during a search': async () => {
      answers[`POST ${P}/requests/search`] = json({
        ...{ found: [], count: 0, tooShort: false, tooLong: false, tooMany: false },
        ...{ next: null, askAgainSeconds: 15 },
      });
      await open();
      await press(boat('one'));
      fireEvent.change(screen.getByLabelText(words.search.label), { target: { value: 'wom' } });
      await pass(1000);
    },
  };

  it.each(Object.entries(begin))('the panel sees what changes, %s', async (_, start) => {
    await start();
    expect(boat('one')).toBeNull();
    await pass(15_000);
    // Everything is as it was.
    expect(times(OPEN_ONE)).toBe(1);
    change('m2', rowOf(requestIn('locked')));
    answers[OPEN_ONE] = json(requestIn('locked'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.linkLock.title);
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(2);
    expect(openings()).toHaveLength(1);
  });

  it('it can be stopped there, and asked', async () => {
    await begin['in a narrow window']();
    await press(button('Stop updating by itself'));
    change('m2', rowOf(requestIn('locked')));
    answers[OPEN_ONE] = json(requestIn('locked'));
    await pass(60_000);
    expect(times(OPEN_ONE)).toBe(1);
    await press(button('Check now'));
    expect(panel()?.textContent).toContain(words.linkLock.title);
    expect(document.body.textContent).toContain(words.requests.checked);
  });

  it('it says when the server is away', async () => {
    await begin['in a narrow window']();
    answers[ON_MAP] = NO_ANSWER;
    answers[MARK] = NO_ANSWER;
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.requests.old);
  });

  it('it asks for the Request itself when there are too many to draw', async () => {
    const none = { askAgainSeconds: 15 };
    answers[ON_MAP] = json({ requests: [], now: none });
    answers[MARK] = json(none);
    await open('/map/one');
    expect(boat('one')).toBeNull();
    answers[OPEN_ONE] = json(requestIn('locked'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.linkLock.title);
    expect(openings()).toHaveLength(1);
  });

  it('nothing of it is seen once the server refuses', async () => {
    await begin['in a narrow window']();
    answers[ON_MAP] = problem(403, 'practice-suspended');
    answers[MARK] = problem(403, 'practice-suspended');
    answers[OPEN_ONE] = problem(403, 'practice-suspended');
    await pass(15_000);
    expect(document.body.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
  });
});

describe('what somebody typed', () => {
  const WARNING = words.map.panel.unsaved;
  const reason = () => screen.getByLabelText<HTMLTextAreaElement>(words.stop.note);
  async function typeReason() {
    await press(button(words.stop.close));
    fireEvent.change(screen.getByLabelText(words.stop.reason), { target: { value: 'OTHER' } });
    fireEvent.change(reason(), { target: { value: 'Told us about a passport' } });
    await pass();
  }

  it('is not lost by one Escape', async () => {
    await open();
    await press(boat('one'));
    await typeReason();
    button(words.stop.keep)?.focus();
    await key('Escape');
    expect(panel()?.textContent).toContain(WARNING);
    expect(focused()).toBe('7KQ-4TX');
    // Whoever goes on is asked again.
    fireEvent.change(reason(), { target: { value: 'Told us about a passport and more' } });
    await pass();
    expect(panel()?.textContent).not.toContain(WARNING);
    reason().focus();
    await key('Escape');
    expect(panel()?.textContent).toContain(WARNING);
    await key('Escape');
    expect(panel()).toBeNull();
    expect(document.activeElement).toBe(boat('one'));
  });

  it('is not lost by an Escape on the Map either, which leaves the keyboard there', async () => {
    await open();
    await press(boat('one'));
    await typeReason();
    island()?.focus();
    await key('Escape');
    expect(panel()?.textContent).toContain(WARNING);
    expect(document.activeElement).toBe(island());
    await key('Escape');
    expect(panel()).toBeNull();
    expect(document.activeElement).toBe(island());
  });

  it('needs no second Escape when it is a note, which is kept', async () => {
    await open();
    await press(boat('one'));
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    button(words.note.save)?.focus();
    await key('Escape');
    expect(panel()).toBeNull();
    await press(boat('one'));
    expect(note().value).toBe('Half a note');
  });

  it('gives way to "Close" at once', async () => {
    await open();
    await press(boat('one'));
    await typeReason();
    await press(button('Close'));
    expect(panel()).toBeNull();
  });

  it('is there again when only the Map was refused', async () => {
    await open();
    await press(boat('one'));
    await typeReason();
    let answer: (response: Response) => void = () => undefined;
    const before = answers[OPEN_ONE];
    answers[MARK] = problem(403, 'practice-suspended');
    answers[OPEN_ONE] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    await pass(15_000);
    // Hidden, and still there.
    const parts = () => reason().closest('[hidden]');
    expect(parts()).toBeTruthy();
    expect(panel()?.textContent).toContain(words.requests.loading);
    answers[MARK] = mark('m1');
    answers[OPEN_ONE] = NO_ANSWER;
    answer(new Response(null, { status: 502 }));
    await pass();
    expect(parts()).toBeTruthy();
    expect(panel()?.textContent).toContain(words.requests.failed);
    if (before) {
      answers[OPEN_ONE] = before;
    }
    await press(button('Try again'));
    expect(parts()).toBeNull();
    expect(reason().value).toBe('Told us about a passport');
  });

  it('is hidden with the names, and comes back', async () => {
    await open();
    await press(boat('one'));
    await typeReason();
    await press(button('Hide names'));
    expect(reason().closest('[hidden]')).toBeNull();
    expect(reason().value).toBe('');
    expect(panel()?.textContent).toContain(words.stop.noteHidden);
    act(() => {
      reason().focus();
    });
    expect(reason().value).toBe('Told us about a passport');
    act(() => {
      button(words.stop.keep)?.focus();
    });
    expect(reason().value).toBe('');
    // It is there all the same.
    await key('Escape');
    expect(panel()?.textContent).toContain(WARNING);
    await press(button('Hide names'));
    expect(reason().value).toBe('Told us about a passport');
  });
});

describe('Escape', () => {
  it('that somebody holds counts once', async () => {
    await open();
    await press(boat('one'));
    note().focus();
    fireEvent.change(note(), { target: { value: 'Half a note' } });
    await key('Escape');
    await key('Escape', { repeat: true });
    await key('Escape', { repeat: true });
    expect(title()).toBe('7KQ-4TX');
  });

  it('that ends a composed character does nothing', async () => {
    await open();
    await press(boat('one'));
    await key('Escape', { keyCode: 229 });
    expect(title()).toBe('7KQ-4TX');
    await key('Escape', { isComposing: true });
    expect(title()).toBe('7KQ-4TX');
  });

  it.each([
    ['a boat', () => boat('two')],
    ['an island', island],
  ])('on %s closes the panel, and stays there', async (_, place) => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    await open();
    await press(boat('one'));
    place()?.focus();
    await key('Escape');
    expect(panel()).toBeNull();
    expect(document.activeElement).toBe(place());
  });

  it.each(['Escape', 'Close'])('%s leads to the island of a boat that is gone', async (way) => {
    answers = answersIn('finished');
    answers[ON_MAP] = map('m1', rowOf(two()));
    await open('/map/one');
    // An address that was opened says nothing about the Old Practice.
    act(() => {
      (document.activeElement as HTMLElement).blur();
    });
    await (way === 'Close' ? press(button('Close')) : key('Escape'));
    expect(document.activeElement).toBe(island());
  });
});

describe('an action that failed when nobody looked', () => {
  const text = words.map.unseen.text.replace('{{reference}}', '7KQ-4TX');
  const failure = () => link(text);

  async function sendAndLeave(status: number) {
    answers = answersIn('toSend');
    answers[ON_MAP] = map('m1', rowOf(requestIn('toSend')), rowOf(two()));
    answers[OPEN_TWO] = json(two());
    let answer: (response: Response) => void = () => undefined;
    answers[`POST ${P}/requests/one/send`] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    await open();
    await press(boat('one'));
    await press(button(words.sending.send));
    await press(boat('two'));
    expect(failure()).toBeUndefined();
    answer(
      status === 204
        ? new Response(null, { status })
        : Response.json({ type: 'about:blank', status, code: 'request-changed' }, { status }),
    );
    await pass();
  }

  it('is said on the Map, until it is opened', async () => {
    await sendAndLeave(409);
    expect(title()).toBe('2ND-XXX');
    expect(failure()?.closest('[aria-live]')).toBeTruthy();
    expect(failure()?.closest('[aria-live]')?.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
    await press(failure());
    expect(title()).toBe('7KQ-4TX');
    expect(focused()).toBe('7KQ-4TX');
    expect(failure()).toBeUndefined();
  });

  it('or until somebody hides it', async () => {
    await sendAndLeave(409);
    await press(button(words.map.unseen.dismiss));
    expect(failure()).toBeUndefined();
    expect(focused()).toBe('Map');
  });

  it('is not said when it went well, or when it was seen', async () => {
    await sendAndLeave(204);
    expect(failure()).toBeUndefined();
    cleanup();
    answers = answersIn('toSend');
    answers[`POST ${P}/requests/one/send`] = problem(409, 'request-changed');
    await open('/map/one');
    await press(button(words.sending.send));
    await press(button('Close'));
    expect(failure()).toBeUndefined();
  });

  it('is not said about what the panel only asked for', async () => {
    await open();
    await press(boat('one'));
    let fail: (reason: Error) => void = () => undefined;
    answers[`POST ${P}/requests/one/history`] = () =>
      new Promise((_, reject) => {
        fail = reject;
      });
    await press(button(words.history.more));
    await press(button('Close'));
    fail(new TypeError('Invented'));
    await pass();
    expect(failure()).toBeUndefined();
  });
});

describe('the signature', () => {
  it('is said once when it came after the page was loaded again, and leads the keyboard on', async () => {
    answers = answersIn('toSign');
    await open();
    await press(boat('one'));
    button(words.signing.show.TABLET)?.focus();
    const before = times(OPEN_ONE);
    // The Map knows both before the form asks.
    const renamed = requestIn('toSign', { patient: 'Wombat Corrected' });
    change('m2', rowOf(renamed));
    answers[OPEN_ONE] = json(renamed);
    await pass(15_000);
    expect(times(OPEN_ONE)).toBe(before + 1);
    expect(panel()?.textContent).toContain('Wombat Corrected');
    expect(panel()?.textContent).not.toContain(words.signedForm.news);
    expect(focused()).toBe(words.signing.show.TABLET);
    const signed = requestIn('toSend', { patient: 'Wombat Corrected' });
    change('m3', rowOf(signed));
    answers[OPEN_ONE] = json(signed);
    await pass(15_000);
    expect(panel()?.textContent.split(words.signedForm.news)).toHaveLength(2);
    expect(focused()).toBe(words.signedForm.save);
    note().focus();
    await pass(60_000);
    expect(panel()?.textContent.split(words.signedForm.news)).toHaveLength(2);
    expect(document.activeElement).toBe(note());
  });

  it('leads the keyboard on only once', async () => {
    answers = answersIn('toSign');
    await open();
    await press(boat('one'));
    button(words.signing.show.TABLET)?.focus();
    await act(async () => {
      fireEvent.click(button('Hide names') ?? document.body);
      await vi.advanceTimersByTimeAsync(0);
    });
    change('m2', rowOf(requestIn('toSend')));
    answers[OPEN_ONE] = json(requestIn('toSend'));
    await pass(15_000);
    expect(panel()?.textContent).toContain(words.signedForm.news);
    expect(button(words.signedForm.save)).toBeUndefined();
    await press(button('Show details'));
    expect(button(words.signedForm.save)).toBeTruthy();
    expect(focused()).toBe('Show details');
  });
});

describe('the list in a narrow window', () => {
  const begin = async () => {
    const listed = (id: string) => ({
      ...rowOf(id === 'one' ? requestIn('sent') : two()),
      ...{ since: '2026-12-20T13:30:00Z', days: 4 },
    });
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_TWO] = json(two());
    answers[LIST] = json({
      requests: [listed('one'), listed('two')],
      next: null,
      now: { mark: 'm1', askAgainSeconds: 15 },
    });
    await open();
    await press(boat('one'));
    await press(button('Close'));
  };
  const row = () => document.activeElement?.closest<HTMLElement>('[data-request]')?.dataset.request;

  it('begins at the boat that had the keyboard last, not at one that was closed before', async () => {
    await begin();
    boat('two')?.focus();
    await resizeTo(700);
    expect(row()).toBe('two');
  });

  it('begins at what was closed there', async () => {
    await begin();
    boat('two')?.focus();
    await resizeTo(700);
    await resizeTo(1366);
    await press(boat('one'));
    await resizeTo(700);
    await press(button('Close'));
    expect(row()).toBe('one');
  });
});

describe('an Old Practice that a patient wrote', () => {
  it('has its own island for each form, and nobody looks for it in the Directory', async () => {
    const oldPractice = { id: 'typed', name: 'Old Quay Clinic', suburb: 'Geelong' };
    const other = requestIn('fromWebsite', { id: 'two', pack: 'other', oldPractice });
    answers[ON_MAP] = map('m1', rowOf(requestIn('fromWebsite')), rowOf(other));
    await open('/map');
    await press(document.getElementById('island-other_typed'));
    expect(window.location.pathname).toBe('/map/old-practice/other_typed');
    expect(title()).toBe('Old Quay Clinic');
    expect(panel()?.textContent).toContain(words.directory.asWritten);
    expect(panel()?.textContent).not.toContain(words.map.island.notFound);
    expect(inPanel().getAllByRole('listitem')).toHaveLength(1);
    expect(asked.some(({ what }) => what.includes('directory/entries'))).toBe(false);
  });
});

describe('an island that', () => {
  const NOBODY = `GET ${P}/directory/entries/nobody`;
  const island = words.map.island;

  it('is unknown is said once, and nothing goes round', async () => {
    const minute = async (entry: string) => {
      cleanup();
      asked = [];
      await open(`/map/old-practice/${entry}`);
      await pass(60_000);
      return ['GET session', `GET ${P}/directory/entries/${entry}`, ON_MAP].map(times);
    };
    const [sessions = 0, ...others] = await minute('harbour');
    answers[NOBODY] = problem(404, 'not-found');
    // Once more who is signed in, and nothing else.
    expect(await minute('nobody')).toEqual([sessions + 1, ...others]);
    expect(others).toEqual([1, 1]);
    expect(panel()?.textContent).toContain(island.notFound);
    expect(panel()?.textContent).not.toContain(island.none);
  });

  it('is unknown keeps its open Requests', async () => {
    answers[ENTRY] = problem(404, 'not-found');
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain(island.notFound);
    expect(inPanel().getAllByRole('listitem')).toHaveLength(1);
  });

  it('somebody else cannot see shows them their own page', async () => {
    await open('/map');
    answers[ENTRY] = problem(404, 'not-found');
    answers['GET session'] = session({ email: 'lou@clinic.example' });
    const before = times('GET session');
    await press(document.getElementById('island-harbour'));
    expect(times('GET session')).toBeGreaterThan(before + 1);
  });

  it('changes is loaded again with the Map, and not more often', async () => {
    await open('/map/old-practice/harbour');
    expect(times(ENTRY)).toBe(1);
    await pass(60_000);
    expect(times(ENTRY)).toBe(1);
    answers[ENTRY] = overview({ phone: '0255509876' });
    change('m2', rowOf(requestIn('locked')));
    await pass(15_000);
    expect(times(ENTRY)).toBe(2);
    expect(panel()?.textContent).toContain('(02) 5550 9876');
    await press(button('Stop updating by itself'));
    await press(button('Check now'));
    expect(times(ENTRY)).toBe(3);
    // What is there stays when there is no answer.
    answers[ENTRY] = NO_ANSWER;
    await press(button('Check now'));
    expect(panel()?.textContent).toContain('(02) 5550 9876');
    expect(panel()?.textContent).toContain(island.old);
    expect(link(island.start)).toBeTruthy();
  });

  it('is still loading says so', async () => {
    let answer: (response: Response) => void = () => undefined;
    answers[ENTRY] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain(words.requests.loading);
    answer(await overview()(new Request('https://invented.example')));
    await pass();
    expect(panel()?.textContent).not.toContain(words.requests.loading);
  });

  it('was merged has the phone number of the one that stayed', async () => {
    answers[ENTRY] = overview({ sameAs: 'bay' }, { staying: { ...BAY, phone: '0255509876' } });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain('(02) 5550 9876');
    expect(panel()?.textContent).not.toContain('(02) 5550 1234');
  });

  it('was merged into one that nobody names says why nothing starts here', async () => {
    answers[ENTRY] = overview({ sameAs: 'bay' });
    await open('/map/old-practice/harbour');
    expect(panel()?.textContent).toContain(island.mergedElsewhere);
    expect(link(island.start)).toBeUndefined();
  });

  it('says nothing about a new Request while they are stopped', async () => {
    answers['GET session'] = session({ newRequestsStopped: true });
    for (const answer of [
      overview({ sameAs: 'bay' }, { staying: BAY }),
      overview({ sameAs: 'bay' }),
      NO_ANSWER,
    ]) {
      cleanup();
      answers[ENTRY] = answer;
      await open('/map/old-practice/harbour');
      expect(panel()?.textContent).not.toMatch(/new Request/);
    }
  });

  it('is open in a window that gets narrow gives way to the list, and is there again', async () => {
    await open();
    await press(document.getElementById('island-harbour'));
    await resizeTo(700);
    expect(panel()).toBeNull();
    expect(times(LIST)).toBe(1);
    await resizeTo(1366);
    expect(title()).toBe('Harbour Medical');
  });
});

describe('the link "Map" on a form', () => {
  const toForm = async () => {
    answers[`POST ${P}/signing-packs/pack/open`] = problem(404, 'not-found');
    answers[`POST ${P}/signing-packs/other/open`] = problem(404, 'not-found');
    await press(link(words.requests.toForm));
  };

  it('never leads to a Request that was open before another one', async () => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_TWO] = json(two({ pack: 'other' }));
    answers[LIST] = json({
      requests: [{ ...rowOf(two()), since: '2026-12-20T13:30:00Z', days: 4 }],
      next: null,
      now: { mark: 'm1', askAgainSeconds: 15 },
    });
    await open();
    await press(boat('one'));
    await press(link(words.requests.title));
    await press(document.querySelector<HTMLElement>('[data-request="two"] a'));
    expect(window.location.pathname).toBe('/requests/two');
    await toForm();
    expect(window.location.pathname).toBe('/prepare/other');
    expect(link('Map')?.getAttribute('href')).toBe('/map');
    await press(link('Map'));
    expect(times(OPEN_ONE)).toBe(1);
  });

  it('nor from a new form, once another one was open', async () => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_TWO] = json(two());
    await open();
    await press(boat('one'));
    const go = async (address: string) => {
      act(() => {
        window.history.pushState(null, '', address);
        window.dispatchEvent(new PopStateEvent('popstate'));
      });
      await pass();
    };
    await go('/requests/two');
    await go('/prepare');
    expect(link('Map')?.getAttribute('href')).toBe('/map');
  });

  it('nor from the form of another one, also while that is loading', async () => {
    answers[`POST ${P}/signing-packs/other/open`] = () => new Promise(() => undefined);
    await open();
    await press(boat('one'));
    act(() => {
      window.history.pushState(null, '', '/prepare/other');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await pass();
    expect(link('Map')?.getAttribute('href')).toBe('/map');
  });

  it('leads nobody else to what was open', async () => {
    await open();
    await press(boat('one'));
    const whose = `${PRACTICE} ${EMAIL}`;
    expect(keptPanel(whose, undefined)).toBe('/map/one');
    expect(keptSlots(whose).size).toBe(1);
    answers['GET session'] = problem(401, 'not-signed-in');
    answers[MARK] = problem(401, 'not-signed-in');
    await pass(15_000);
    expect(panel()).toBeNull();
    expect(keptPanel(whose, undefined)).toBeUndefined();
    expect(keptSlots(whose).size).toBe(0);
    const lou = 'lou@clinic.example';
    answers['GET session'] = session({ email: lou });
    cleanup();
    await open('/prepare');
    expect(link('Map')?.getAttribute('href')).toBe('/map');
  });

  it('leads nobody else to it when the session goes over to them', async () => {
    await open();
    await press(boat('one'));
    await press(link(words.requests.start));
    expect(link('Map')?.getAttribute('href')).toBe('/map/one');
    answers['GET session'] = session({ email: 'lou@clinic.example' });
    await look(false);
    await look(true);
    expect(link('Map')?.getAttribute('href')).toBe('/map');
  });
});

describe('"Back" of the browser', () => {
  it('leaves the Map in one step, whatever was open beside it', async () => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('sent')), rowOf(two()));
    answers[OPEN_TWO] = json(two());
    await open();
    const push = vi.spyOn(window.history, 'pushState');
    await press(boat('one'));
    await press(boat('two'));
    await press(link('All open Requests to Harbour Medical'));
    await press(inPanel().getByRole('link', { name: /^Wombat/ }));
    await press(island());
    await press(button('Close'));
    await press(island());
    await key('Escape');
    expect(window.location.pathname).toBe('/map');
    expect(push).not.toHaveBeenCalled();
    // Another page does.
    await press(link('All requests'));
    expect(push).toHaveBeenCalledTimes(1);
  });
});

describe('a press for another tab', () => {
  it('leaves no trace here', async () => {
    await open();
    boat('one')?.focus();
    await act(async () => {
      // The browser would open the other tab.
      boat('one')?.addEventListener('click', (event) => {
        event.preventDefault();
      });
      boat('one')?.dispatchEvent(
        new MouseEvent('click', { bubbles: true, cancelable: true, ctrlKey: true }),
      );
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(panel()).toBeNull();
    const h1 = document.querySelector('h1');
    h1?.focus();
    act(() => {
      window.history.pushState(null, '', '/map/one');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await pass();
    expect(title()).toBe('7KQ-4TX');
    expect(document.activeElement).toBe(h1);
  });

  it.each([
    ['a boat', () => boat('one')],
    ['an island', () => island()],
  ])('stays closed when the mouse is let go beside %s', async (_, find) => {
    answers[ON_MAP] = map('m1', rowOf(requestIn('toSend')));
    answers[OPEN_ONE] = json(requestIn('toSend'));
    await open();
    const link = find();
    if (!link) {
      throw new Error('It is not on the Map');
    }
    vi.spyOn(link, 'getBoundingClientRect').mockReturnValue(new DOMRect(100, 100, 50, 40));
    const click = (clientX: number, clientY: number, pointerType: string) => {
      const event = createEvent.click(link, { detail: 1, clientX, clientY });
      Object.defineProperty(event, 'pointerType', { value: pointerType });
      return fireEvent(link, event);
    };
    for (const [clientX, clientY] of [
      [99, 120],
      [151, 120],
      [120, 99],
      [120, 141],
    ] as const) {
      // What was pressed answers false when nothing may follow.
      expect(click(clientX, clientY, 'mouse')).toBe(false);
      await pass();
      expect(window.location.pathname).toBe('/map');
    }
    click(120, 120, 'mouse');
    await pass();
    expect(window.location.pathname).not.toBe('/map');
    await press(button('Close'));
    expect(window.location.pathname).toBe('/map');
    // This is how Firefox tells of a key.
    click(0, 0, '');
    await pass();
    expect(window.location.pathname).not.toBe('/map');
  });

  it.each(['metaKey', 'ctrlKey', 'shiftKey', 'altKey'])('has %s', (name) => {
    const plain = { button: 0, metaKey: false, ctrlKey: false, shiftKey: false, altKey: false };
    expect(isPlainPress(plain as never)).toBe(true);
    expect(isPlainPress({ ...plain, [name]: true } as never)).toBe(false);
    expect(isPlainPress({ ...plain, button: 1 } as never)).toBe(false);
  });
});
