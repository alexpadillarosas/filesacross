import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import type { OpenedRequest } from './api/requests';
import { App } from './App';
import { EntryNews } from './features/requests/EntryNews';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';

/** The Super Admin decides about entries of the Directory that look alike (Story 3.11). */

const EMAIL = 'robin@filesacross.example';
const LIST = 'GET directory/waiting';
const ENTRY = 'GET directory/waiting/new';
const SEARCH = 'POST directory/waiting/new/search';
const DECIDE = 'POST directory/waiting/new/decision';
const SAID = words.duplicates;

const entry = (id: string, name: string, more: object = {}) => ({
  ...{ id, name, suburb: 'Dubbo', state: 'NSW', phone: '0255501010' },
  ...{ listing: `https://listing.example/${id}`, emailState: 'NOT_CONFIRMED' },
  ...more,
});
const waiting = (id: string, name: string, more: object = {}) => ({
  oldPractice: entry(id, name),
  ...{ practice: 'p', practiceName: 'Invented Practice', addedBy: 'Kim Invented' },
  ...{ addedAt: '2026-12-24T01:00:00Z', unusual: false, tooManyWords: false },
  ...more,
});
const alike = (id: string, name: string, more: object = {}, ofEntry: object = {}) => ({
  oldPractice: entry(id, name, ofEntry),
  ...{ samePhone: true, similarName: true, waiting: false },
  ...more,
});
const MIDDLE = alike(
  'middle',
  'Middle Street Clinic',
  {},
  { emailState: 'CONFIRMED', email: 'records@middle.example' },
);
const OPEN = { entry: waiting('new', 'Middle St Medical'), similar: [MIDDLE], more: false };
const json = (body: object) => () => Response.json(body);
const refused =
  (status: number, code: string, more: object = {}) =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const unreachable = () => Promise.reject(new TypeError('failed'));
const done = () => new Response(null, { status: 204 });
const OURS = nameOfPalette(LAVENDER);

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let sent: { what: string; body: unknown }[];

const settle = () => act(() => vi.advanceTimersByTimeAsync(0));
const main = () => screen.getByRole('main').textContent;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const bodies = (what: string) => sent.filter((one) => one.what === what).map(({ body }) => body);
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await settle();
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
  await settle();
}

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sent = [];
  answers = {
    'GET session': json({
      ...{ role: 'SUPER_ADMIN', state: 'SIGNED_IN', email: EMAIL, mode: 'SYSTEM', modeVersion: 0 },
      ...{ palette: OURS, startPalette: OURS, paletteVersion: 0, endsInSeconds: 28_800 },
      ...{ warnInSeconds: 28_200, suspended: false, helpEnded: false, newRequestsStopped: false },
    }),
    [LIST]: json({ entries: [waiting('new', 'Middle St Medical')], more: false }),
    [ENTRY]: json(OPEN),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    sent.push({ what, body: request.method === 'POST' ? await request.json() : undefined });
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer();
  });
});

afterEach(() => {
  cleanup();
  server.mockReset();
  vi.useRealTimers();
});

describe('the list of entries to decide', () => {
  it('names the entry, the practice and the time, part by part', async () => {
    answers[LIST] = json({ entries: [waiting('new', 'Middle St Medical')], more: true });
    await open('/duplicates');
    expect(heading()).toBe('Old Practices to decide');
    expect(screen.getByRole('link', { name: 'Middle St Medical, Dubbo, NSW' })).toBeTruthy();
    expect(main()).toContain('Invented Practice');

    const next = 'GET directory/waiting?after=new';
    answers[next] = unreachable;
    await press('Show later ones');
    expect(main()).toContain(SAID.loadFailed);
    expect(main()).toContain('Middle St Medical');
    answers[next] = json({ entries: [waiting('two', 'Hill Rooms')], more: false });
    await press(words.directory.again);
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(main()).not.toContain(SAID.loadFailed);
    expect(screen.queryByRole('button', { name: 'Show later ones' })).toBeNull();
  });

  it('says when nothing waits', async () => {
    answers[LIST] = json({ entries: [], more: false });
    await open('/duplicates');
    expect(main()).toContain(SAID.none);
  });

  it.each([true, false])('is for the Super Admin alone, suspended: %s', async (suspended) => {
    answers['GET session'] = json({
      ...{ role: 'STAFF', state: 'SIGNED_IN', practice: 'p', email: EMAIL, mode: 'SYSTEM' },
      ...{ modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
      ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, suspended, helpEnded: false },
      ...{ newRequestsStopped: false, timeZone: 'Australia/Sydney' },
    });
    for (const address of ['/duplicates', '/duplicates/new']) {
      await open(address);
      expect(sent.map(({ what }) => what)).not.toContain(LIST);
      expect(sent.map(({ what }) => what)).not.toContain(ENTRY);
      if (!suspended) {
        expect(heading()).toBe('Home');
      }
      cleanup();
    }
  });
});

describe('one entry', () => {
  it('stands beside what looks like it, and asks before anything is decided', async () => {
    await open('/duplicates/new');
    expect(heading()).toBe('Decide about this entry');
    expect(main()).toContain(SAID.alike.both);
    expect(main()).toContain('records@middle.example');
    expect(main()).toContain(SAID.leaveIt);
    await press('It is the same clinic as Middle Street Clinic, Dubbo, NSW');
    expect(heading()).toBe('Are they the same clinic?');
    expect(main()).toContain('All Requests for it move to Middle Street Clinic');
    expect(main()).toContain(SAID.final);

    await press('Yes, the same clinic');
    expect(main()).toContain(SAID.onePlaceMissing);
    expect(bodies(DECIDE)).toEqual([]);
    fireEvent.click(screen.getByRole('checkbox', { name: /^Both web pages belong/ }));
    answers[DECIDE] = done;
    answers[ENTRY] = json({
      ...{ similar: [], more: false },
      decision: 'SAME',
      staying: MIDDLE.oldPractice,
    });
    await press('Yes, the same clinic');
    expect(bodies(DECIDE)).toEqual([
      { pressedBy: EMAIL, decision: 'SAME', staying: 'middle', onePlace: true, shown: ['middle'] },
    ]);
    expect(main()).toContain(SAID.done.SAME);
    expect(main()).toContain('it is the same clinic as Middle Street Clinic, Dubbo.');
    expect(screen.queryByRole('button', { name: /same clinic/ })).toBeNull();
  });

  it.each([
    ['Different clinics', 'Are they different clinics?', 'Yes, different clinics', 'DIFFERENT'],
    ['Reject the new entry', 'Reject this entry?', 'Yes, reject it', 'REJECTED'],
  ] as const)('can be decided with "%s"', async (choice, question, yes, decision) => {
    await open('/duplicates/new');
    await press(choice);
    expect(heading()).toBe(question);
    await press(SAID.back);
    expect(heading()).toBe('Decide about this entry');
    await press(choice);
    expect(main()).toContain(SAID.effect[decision]);
    // Whoever says that they are different reads which ones once more.
    expect(main().includes('Middle Street Clinic, Dubbo, NSW')).toBe(decision === 'DIFFERENT');
    expect(screen.queryByRole('checkbox')).toBeNull();

    // No answer came. It may have been saved, so the same is sent again.
    answers[DECIDE] = unreachable;
    await press(yes);
    expect(main()).toContain(SAID.refused.failed);
    answers[DECIDE] = done;
    answers[ENTRY] = json({ similar: [], more: false, decision });
    await press(yes);
    const said = { pressedBy: EMAIL, decision, shown: ['middle'] };
    expect(bodies(DECIDE)).toEqual([said, said]);
    expect(main()).toContain(SAID.done[decision]);
    expect(main()).toContain(SAID.decided[decision]);
  });

  it('shows a new one that looks like it before it is asked again', async () => {
    await open('/duplicates/new');
    await press('Different clinics');
    answers[DECIDE] = refused(409, 'entry-similar', {
      similar: [MIDDLE, alike('hill', 'Hill Rooms', { similarName: false })],
      more: true,
    });
    await press('Yes, different clinics');
    expect(heading()).toBe('Decide about this entry');
    expect(main()).toContain(SAID.refused['entry-similar']);
    expect(main()).toContain('Hill Rooms');
    expect(main()).toContain('More entries look like it than these 2.');
    answers[DECIDE] = done;
    await press('Different clinics');
    await press('Yes, different clinics');
    expect(bodies(DECIDE)[1]).toMatchObject({ shown: ['middle', 'hill'] });
  });

  it.each(['entry-decided', 'entry-waits', 'entry-gone', 'entry-in-use'] as const)(
    'is loaded again after "%s"',
    async (code) => {
      await open('/duplicates/new');
      await press('Reject the new entry');
      answers[DECIDE] = refused(409, code, { similar: [], more: false });
      answers[ENTRY] = json({ similar: [], more: false, decision: 'DIFFERENT' });
      await press('Yes, reject it');
      expect(main()).toContain(SAID.refused[code]);
      expect(main()).toContain(SAID.decided.DIFFERENT);
    },
  );

  it('is accepted when nothing looks like it', async () => {
    answers[ENTRY] = json({ entry: waiting('new', 'Мiddle'), similar: [], more: false });
    await open('/duplicates/new');
    expect(screen.queryByRole('button', { name: SAID.different })).toBeNull();
    await press('Accept this clinic');
    expect(heading()).toBe('Accept this clinic?');
    expect(main()).toContain(SAID.effect.DIFFERENT);
    answers[DECIDE] = done;
    answers[ENTRY] = json({ similar: [], more: false, decision: 'DIFFERENT' });
    await press('Yes, accept this clinic');
    expect(bodies(DECIDE)).toEqual([{ pressedBy: EMAIL, decision: 'DIFFERENT', shown: [] }]);
    expect(main()).toContain(SAID.done.ACCEPT);
  });

  it('counts all that the page showed, also by a search', async () => {
    await open('/duplicates/new');
    fireEvent.change(screen.getByLabelText(words.directory.search), { target: { value: 'hill' } });
    const more = { more: false, tooShort: false, tooLong: false };
    answers[SEARCH] = json({ ...more, entries: [alike('hill', 'Hill Rooms')] });
    await press('Search');
    await press('Different clinics');
    // What it shows now isn't what it showed before, but both were seen.
    answers[DECIDE] = refused(409, 'entry-similar', {
      similar: [alike('dune', 'Dune Rooms')],
      more: true,
    });
    await press('Yes, different clinics');
    answers[DECIDE] = done;
    await press('Different clinics');
    await press('Yes, different clinics');
    expect(bodies(DECIDE)).toMatchObject([
      { shown: ['middle', 'hill'] },
      { shown: ['middle', 'hill', 'dune'] },
    ]);
  });

  it('warns when one practice stands behind the entry that would stay', async () => {
    const behind = { addedBy: 'First Practice', confirmedBy: 'First Practice', onePractice: true };
    answers[ENTRY] = json({ ...OPEN, similar: [{ ...MIDDLE, ...behind }] });
    await open('/duplicates/new');
    expect(main()).toContain(SAID.onePractice);
    expect(main()).toContain(`${SAID.confirmedBy}First Practice`);
    await press('It is the same clinic as Middle Street Clinic, Dubbo, NSW');
    expect(main()).toContain(SAID.onePractice);
    expect(main()).toContain(`${SAID.confirmedBy}First Practice`);
    cleanup();
    // The Super Admin looked at that page already.
    answers[ENTRY] = json({ ...OPEN, similar: [{ ...MIDDLE, ...behind, checkedByUs: true }] });
    await open('/duplicates/new');
    expect(main()).toContain(SAID.checkedByUs);
    expect(main()).not.toContain(SAID.onePractice);
    cleanup();
    answers[ENTRY] = json({
      ...OPEN,
      similar: [{ ...MIDDLE, addedBy: 'First Practice', confirmedBy: 'Second Practice' }],
    });
    await open('/duplicates/new');
    expect(main()).toContain(`${SAID.confirmedBy}Second Practice`);
    expect(main()).not.toContain(SAID.onePractice);
  });

  it('offers none that waits itself or that was rejected', async () => {
    answers[ENTRY] = json({
      ...OPEN,
      similar: [
        alike('also', 'Middle Street Rooms', { waiting: true, samePhone: false }),
        alike('bad', 'Middle House', { similarName: false }, { rejected: true }),
      ],
    });
    await open('/duplicates/new');
    expect(screen.queryByRole('button', { name: /same clinic/ })).toBeNull();
    expect(main()).toContain(SAID.waitsToo);
    expect(main()).toContain(SAID.rejectedBefore);
    const other = screen.getByRole('link', { name: /^Decide about Middle Street Rooms/ });
    expect(other.getAttribute('href')).toBe('/duplicates/also');
  });

  it('can be the same as one that is only found by a search', async () => {
    answers[ENTRY] = json({
      entry: waiting('new', 'Мiddle', { unusual: true, tooManyWords: true }),
      similar: [],
      more: false,
    });
    await open('/duplicates/new');
    expect(main()).toContain(SAID.similarNone);
    expect(main()).toContain(SAID.unusual);
    expect(main()).toContain(SAID.tooManyWords);
    fireEvent.change(screen.getByLabelText(words.directory.search), {
      target: { value: 'middle' },
    });
    const found = { more: false, tooShort: false, tooLong: false };
    answers[SEARCH] = unreachable;
    await press('Search');
    expect(main()).toContain(words.directory.failed);
    answers[SEARCH] = json({ ...found, entries: [MIDDLE] });
    await press('Search');
    expect(bodies(SEARCH)).toEqual([{ text: 'middle' }, { text: 'middle' }]);
    expect(main()).not.toContain(words.directory.failed);
    await press('It is the same clinic as Middle Street Clinic, Dubbo, NSW');
    expect(heading()).toBe('Are they the same clinic?');
    expect(within(screen.getByRole('main')).getAllByText('Middle Street Clinic')).toBeTruthy();
  });

  it('says when it isn’t there, and when the server didn’t answer', async () => {
    answers[ENTRY] = refused(404, 'not-found');
    await open('/duplicates/new');
    expect(main()).toContain(SAID['not-found']);
    cleanup();
    answers[ENTRY] = unreachable;
    await open('/duplicates/new');
    expect(main()).toContain(SAID.loadFailed);
    answers[ENTRY] = json(OPEN);
    await press(words.directory.again);
    expect(main()).toContain('Middle Street Clinic');
  });
});

describe('what a Request says about its entry', () => {
  const old = entry('new', 'Middle St Medical');
  const show = (more: object) => {
    const request = { pack: 'pack', status: 'WAITING_FOR_SIGNATURE', oldPractice: old, ...more };
    render(
      <BrowserRouter>
        <EntryNews request={request as unknown as OpenedRequest} />
      </BrowserRouter>,
    );
    return document.body.textContent;
  };
  const correct = () => screen.queryByRole('link', { name: words.signing.correct });

  it('is nothing for a usual one, or after the signature', () => {
    expect(show({})).toBe('');
    expect(show({ status: 'READY_TO_SEND', staying: MIDDLE.oldPractice })).toBe('');
  });

  it('is that another one must be chosen', () => {
    expect(show({ oldPractice: { ...old, rejected: true } })).toContain(
      words.request.entry.rejected,
    );
    expect(correct()?.getAttribute('href')).toBe('/prepare/pack');
  });

  it('is that it moves, or that one of two must go', () => {
    expect(show({ staying: MIDDLE.oldPractice })).toContain('Middle Street Clinic');
    expect(correct()).toBeNull();
    cleanup();
    expect(show({ staying: MIDDLE.oldPractice, twice: 'OPEN' })).toContain('Middle St Medical');
    expect(correct()).toBeTruthy();
    cleanup();
    expect(show({ twice: 'OPEN' })).toContain(words.request.entry.twiceHere);
    expect(correct()).toBeTruthy();
  });

  it('is after the signature only that one of two must go, for the one that can be sent', () => {
    const status = 'READY_TO_SEND';
    const both = () => screen.queryByRole('link', { name: words.missing.toBoth });
    expect(show({ status, twice: 'OPEN' })).toContain(words.request.entry.twiceSigned);
    expect(both()?.getAttribute('href')).toBe('/prepare/pack');
    cleanup();
    // The part about sending says it for the other one.
    expect(show({ status, twice: 'OPEN', staying: MIDDLE.oldPractice })).toBe('');
    cleanup();
    expect(show({ status, twice: 'COMPLETE' })).toContain('has already completed a Request');
    expect(both()).toBeNull();
  });
});
