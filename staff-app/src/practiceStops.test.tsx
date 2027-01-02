import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import { waiting } from './testing/inventedRequests';

/** Suspending a practice, and stopping its new Requests (Story 6.2). */

const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const STOP = '0190c1a0-0000-7000-8000-0000000000aa';
const NAME = 'Invented Harbour Practice';
const P = `practices/${PRACTICE}`;
const STOPS = `GET ${P}/stops`;
const ARRIVALS = `GET ${P}/arrivals`;
const SUSPEND = `POST ${P}/suspend`;
const END = `POST ${P}/suspend/end`;
const LIST = `POST ${P}/requests/list`;
const PACK = 'pack-of-one';
const OPEN = `POST ${P}/requests/one/open`;
const CONTACT = words.contact;

const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
const OURS = nameOfPalette(LAVENDER);
const session = (more: object) => () =>
  Response.json({
    ...{ role: 'SUPER_ADMIN', state: 'SIGNED_IN', email: 'robin@clinic.example', helpEnded: false },
    ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, suspended: false },
    newRequestsStopped: false,
    ...more,
  });
const ofPractice = (more: object, role = 'STAFF') =>
  session({ role, practice: PRACTICE, timeZone: 'Australia/Sydney', ...more });

const stop = (more: object = {}) => ({
  ...{ id: STOP, kind: 'SUSPENDED', reason: 'Invented reason', startedBy: 'Robin Invented' },
  startedAt: '2026-12-10T01:00:00Z',
  ...more,
});
const page = (all: object[], more: object = {}) =>
  Response.json({
    ...{ id: PRACTICE, name: NAME, abn: '47999999901', state: 'NSW' },
    ...{ openRequests: 3, people: 2, stops: all },
    ...more,
  });
const stops = (...all: object[]) => page(all);
/** After a press that did it, and after one that found it done already. */
const didIt = (...all: object[]) => page(all, { isNew: true });
const wasSo = (...all: object[]) => page(all, { isNew: false });
const arrivals = (...counts: [number, number, number, number]) =>
  Response.json(
    ['USB', 'PAPER', 'SECURE_MESSAGING', 'OTHER'].map((route, place) => ({
      ...{ route, count: counts[place] },
    })),
  );
const over = { endedAt: '2026-12-20T01:00:00Z', endedBy: 'Robin Invented' };

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const status = () => screen.getByRole('status').textContent;
const button = (name: string) => screen.queryByRole('button', { name });
const links = () => screen.queryAllByRole('link').map((link) => link.textContent);
const main = () => screen.getByRole('main').textContent;
const typeReason = (text: string) => {
  fireEvent.change(screen.getByLabelText('Reason'), { target: { value: text } });
};
const sent = (what: string) => asked.filter((one) => one.what === what).map(({ body }) => body);
async function open(address: string) {
  window.history.replaceState(null, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': session({}),
    'GET remembered-computers': () => Response.json({ remembered: false, possible: true }),
    [STOPS]: () => stops(),
    [ARRIVALS]: () => arrivals(0, 0, 0, 0),
    [`GET ${P}/people`]: () =>
      Response.json({
        practiceName: NAME,
        people: [
          {
            ...{ id: '1', name: 'Kim Invented', email: 'kim@clinic.example', timesSent: 1 },
            ...{ role: 'PRACTICE_ADMIN', state: 'JOINED', resetNeedsCall: true },
          },
          {
            ...{ id: '2', name: 'Lee Invented', email: 'lee@clinic.example', timesSent: 1 },
            ...{ role: 'STAFF', state: 'WAITING', resetNeedsCall: false },
          },
          ...['RESET', 'RESET_EXPIRED', 'EXPIRED'].map((state) => ({
            ...{ id: state, name: `Pat ${state}`, email: `${state}@clinic.example` },
            ...{ role: 'STAFF', state, resetNeedsCall: false, timesSent: 1 },
          })),
        ],
      }),
    [`GET ${P}`]: () =>
      Response.json({
        name: NAME,
        check: { version: 1, checked: true, stopped: false, changed: [] },
      }),
    [LIST]: () => Response.json({ requests: [] }),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const text = await request.text();
    asked.push({ what, body: text ? JSON.parse(text) : undefined });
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

describe('the people of a suspended practice', () => {
  it.each(['STAFF', 'PRACTICE_ADMIN'])('see one page at every address: %s', async (role) => {
    answers['GET session'] = ofPractice({ suspended: true }, role);
    for (const address of [
      ...['/', '/practice', '/practice/history', '/settings', '/old-practices', '/prepare'],
      ...[`/prepare/${STOP}`, '/requests', '/requests/finished', `/requests/${STOP}`],
      ...['/people', '/people/history', `/stops/${PRACTICE}`, '/practices', '/unknown'],
      ...['/practice/poster', `/public-pages/${PRACTICE}`],
    ]) {
      await open(address);
      expect(heading(), address).toBe("Your practice's account is suspended");
      cleanup();
    }
    // Nothing of the practice was even asked for.
    expect(asked.every(({ what }) => what === 'GET session')).toBe(true);
  });

  it('learn whom to contact, and neither why nor since when', async () => {
    answers['GET session'] = ofPractice({ suspended: true });
    await open('/');

    expect(main()).toContain('Nothing was deleted.');
    expect(main()).toContain(CONTACT);
    expect(main()).not.toMatch(/\d|reason/i);
    expect(links()).toEqual(['Account security']);
    expect(screen.getAllByRole('button').map((one) => one.textContent)).toEqual(['Sign out']);
  });

  it('reach their security page, and from there the colours', async () => {
    answers['GET session'] = ofPractice({ suspended: true });
    await open('/security');
    expect(heading()).toBe('Account security');
    fireEvent.click(screen.getByRole('link', { name: 'Colours' }));
    await pass(0);
    expect(heading()).toBe('Colours');
  });

  it('lose an open page by itself, and get it back', async () => {
    answers['GET session'] = ofPractice({});
    await open('/requests');
    expect(heading()).toBe('All requests');
    answers['GET session'] = ofPractice({ suspended: true });
    await pass(3000);
    expect(heading()).toBe("Your practice's account is suspended");
    answers['GET session'] = ofPractice({});
    await pass(3000);
    expect(heading()).toBe('All requests');
  });
});

describe('a practice without new Requests', () => {
  const LINE = `${words.noNewRequests} ${CONTACT}`;

  const PREPARE = words.requests.start;
  const SEND = words.sending.send;
  const change = async (areStopped: boolean) => {
    answers['GET session'] = ofPractice({ newRequestsStopped: areStopped });
    await pass(3000);
  };
  const entry = {
    ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
    ...{ phone: '0255501234', listing: 'https://a.example/', emailState: 'CONFIRMED' },
  };
  const signed =
    (missing: string[], more: object = {}) =>
    () =>
      Response.json({
        ...{ id: 'one', reference: '7KQ-4TX', patient: 'Zoë Invented', status: 'READY_TO_SEND' },
        ...{ since: '2026-12-20T13:30:00Z', days: 4, pack: PACK, packVersion: 1, missing: [] },
        ...{ canCheckPatient: false, notBelieved: false, oldPractice: entry, moreHistory: false },
        waiting,
        ...{ dateOfBirth: '1961-04-03', phone: '0491570006', someoneElseSigns: false, history: [] },
        sending: {
          ...{ version: 0, address: 'records@harbour.example', urgent: false, missing, others: [] },
        },
        answers: [],
        ...{
          notes: [],
          moreNotes: false,
          refusedToo: [],
          perhapsWrong: [],
          rounds: [],
          ended: [],
          askedFiles: [],
        },
        ...more,
      });
  /** What it was sent with, and what the Old Practice answered to it (Story 3.7). */
  const answered = (kind: string, more: object) => ({
    sent: {
      ...{ address: 'records@harbour.example', urgent: false, emailState: 'DELIVERED' },
      earlier: [],
    },
    answers: [{ id: 'given', kind, at: '2026-12-23T01:02:03Z' }],
    ...more,
  });
  const refused = answered('CANNOT_SEND', {
    status: 'REFUSED',
    stop: { others: 0, keptDays: 60 },
  });
  const ANOTHER = [words.answer.another, words.answer.new, words.request.correctedTitle];

  it.each(['/', '/requests', '/requests/finished'])(
    'reads why at %s, without a way to a new one',
    async (address) => {
      answers['GET session'] = ofPractice({});
      await open(address);
      expect(main()).not.toContain(LINE);
      expect(links()).toContain(PREPARE);
      await change(true);
      expect(main()).toContain(LINE);
      expect(links()).not.toContain(PREPARE);
      await change(false);
      expect(links()).toContain(PREPARE);
    },
  );

  it('gets no form, until new ones are allowed again', async () => {
    answers['GET session'] = ofPractice({ newRequestsStopped: true });
    await open('/prepare');
    expect(main()).toContain(LINE);
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(button(words.request.prepare)).toBeNull();
    await change(false);
    expect(main()).not.toContain(LINE);
    expect(screen.getByLabelText(words.request.field.name)).toBeDefined();
  });

  it('keeps a form that somebody has begun, and says why it can not be sent off', async () => {
    answers['GET session'] = ofPractice({});
    await open('/prepare');
    const name = () => screen.getByLabelText<HTMLInputElement>(words.request.field.name);
    fireEvent.change(name(), { target: { value: 'Zoë Half' } });
    await change(true);
    expect(name().value).toBe('Zoë Half');
    fireEvent.change(name(), { target: { value: 'Zoë Half-Typed' } });
    const prepare = screen.getByRole('button', { name: words.request.prepare });
    expect(prepare.getAttribute('aria-disabled')).toBe('true');
    const why = document.getElementById(prepare.getAttribute('aria-describedby') ?? '');
    expect(why?.textContent).toBe(words.request.off);
    const form = prepare.closest('form');
    if (form) {
      fireEvent.click(prepare);
      fireEvent.submit(form);
    }
    await pass(0);
    expect(sent(`POST ${P}/signing-packs`)).toEqual([]);

    await change(false);
    expect(name().value).toBe('Zoë Half-Typed');
    expect(main()).not.toContain(words.request.off);
    answers[`POST ${P}/signing-packs`] = problem(503, 'temporarily-unavailable');
    await press(words.request.prepare);
    expect(sent(`POST ${P}/signing-packs`)).toHaveLength(1);
  });

  // The page can be older than the stop, so the server had nothing to say against it.
  it.each([[[]], [['PRODUCT_OFF']]])(
    'reads why a signed Request can not be sent: %j',
    async (missing) => {
      answers[OPEN] = signed([]);
      answers['GET session'] = ofPractice({});
      await open('/requests/one');
      expect(button(SEND)).not.toBeNull();
      expect(links()).toContain(words.request.correctedTitle);
      cleanup();

      answers[OPEN] = signed(missing);
      await open('/requests/one');
      await change(true);
      expect(main()).toContain(LINE);
      expect(main()).not.toContain(words.missing.startOne);
      expect(button(SEND)).toBeNull();
      expect(links()).not.toContain(words.request.correctedTitle);
    },
  );

  it('can still send a refused Request again, but ask nobody else', async () => {
    const again = words.sending.sendAgain;
    answers[OPEN] = signed([], refused);
    answers['GET session'] = ofPractice({});
    await open('/requests/one');
    expect(button(again)).not.toBeNull();
    expect(links()).toContain(words.answer.another);
    expect(main()).toContain(words.answer.refusedHelp);

    await change(true);
    expect(main().split(LINE)).toHaveLength(2);
    expect(main()).toContain(words.answer.refusedHelpStopped);
    expect(main()).not.toContain(words.answer.anotherHelp);
    expect(links()).not.toContain(words.answer.another);
    answers[`POST ${P}/requests/one/send-again`] = problem(503, 'temporarily-unavailable');
    await press(again);
    expect(sent(`POST ${P}/requests/one/send-again`)).toHaveLength(1);
  });

  it('can send a Request again and confirm a stopped address, but propose no other one', async () => {
    const old = {
      ...{ address: 'old@harbour.example', urgent: false, emailState: 'DELIVERED' },
      ...{ addressNews: 'REPLACED', earlier: [] },
    };
    answers[OPEN] = signed([], { status: 'SENT', sent: old });
    answers['GET session'] = ofPractice({ newRequestsStopped: true });
    await open('/requests/one');
    expect(button(words.sending.sendAgain)).not.toBeNull();
    cleanup();

    answers[OPEN] = signed(['ADDRESS_STOPPED'], {
      status: 'SENT',
      sent: { ...old, addressNews: 'STOPPED' },
    });
    answers[`GET ${P}/directory/entries/harbour`] = () =>
      Response.json({
        ...{ oldPractice: { ...entry, emailState: 'NOT_CONFIRMED' }, address: 'STOPPED' },
        ...{ changeProposed: false, missingChecks: [], needsSecond: false, onlyFilesAcross: false },
      });
    await open('/requests/one');
    fireEvent.click(screen.getByRole('link', { name: words.missing.toOldPractice }));
    await pass(0);
    expect(button(words.call.startStopped)).not.toBeNull();
    expect(button(words.change.start)).toBeNull();
    expect(main()).toContain(LINE);
    cleanup();

    // The first confirmation of an address is new work.
    answers[OPEN] = signed(['ADDRESS'], { status: 'SENT', sent: old });
    answers[`GET ${P}/directory/entries/harbour`] = () =>
      Response.json({
        ...{ oldPractice: { ...entry, emailState: 'NOT_CONFIRMED' }, address: 'NOT_CONFIRMED' },
        ...{ changeProposed: false, missingChecks: [], needsSecond: false, onlyFilesAcross: false },
      });
    await open('/requests/one');
    fireEvent.click(screen.getByRole('link', { name: words.missing.toOldPractice }));
    await pass(0);
    expect(button(words.call.start)).toBeNull();
    expect(main()).toContain(LINE);
  });

  it('has no way to a new form for a refused Request that needs a new signature', async () => {
    answers[OPEN] = signed(['NEW_SIGNATURE'], refused);
    answers['GET session'] = ofPractice({});
    await open('/requests/one');
    expect(links()).toContain(words.answer.new);
    await change(true);
    for (const link of ANOTHER) {
      expect(links()).not.toContain(link);
    }
    expect(main()).toContain(LINE);
  });

  it('can resume, but prepares no new one when the link is over', async () => {
    const waiting = (link: string) =>
      signed(
        [],
        answered('NEEDS_HELP', {
          ...{ status: 'CANNOT_UPLOAD', sending: undefined },
          resume: { until: '2027-02-22T01:02:03Z', link },
        }),
      );
    answers[OPEN] = waiting('WORKS');
    answers['GET session'] = ofPractice({ newRequestsStopped: true });
    await open('/requests/one');
    expect(button(words.answer.resume)).not.toBeNull();
    expect(main()).not.toContain(LINE);
    cleanup();

    answers[OPEN] = waiting('ENDED');
    await open('/requests/one');
    expect(main()).toContain(words.answer.over);
    expect(main()).not.toContain(words.answer.overNew);
    expect(main()).toContain(LINE);
    expect(links()).not.toContain(words.answer.new);
    await change(false);
    expect(main()).toContain(words.answer.overNew);
    expect(links()).toContain(words.answer.new);
  });
});

describe('the list of Requests after a suspension', () => {
  it.each([
    [1, 'The time to send 1 signed Request ran out meanwhile, so it may have ended.'],
    [4, 'The time to send 4 signed Requests ran out meanwhile, so they may have ended.'],
  ])('says that %i may have ended', async (count, text) => {
    answers['GET session'] = ofPractice({});
    answers[LIST] = () =>
      Response.json({
        requests: [],
        endedMeanwhile: [
          {
            ...{ from: '2026-12-01T01:00:00Z', to: '2026-12-11T01:00:00Z', count },
            signedUntil: '2026-06-09T01:00:00Z',
          },
        ],
      });
    await open('/requests');
    expect(main()).toContain('suspended from 1 December 2026 to 11 December 2026.');
    expect(main()).toContain(text);
    expect(main()).toContain('9 June 2026');
  });

  it('has a line for each suspension', async () => {
    answers['GET session'] = ofPractice({});
    const span = (from: string, to: string, count: number) => ({
      ...{ from: `${from}T01:00:00Z`, to: `${to}T01:00:00Z`, count },
      signedUntil: '2026-06-09T01:00:00Z',
    });
    answers[LIST] = () =>
      Response.json({
        requests: [],
        endedMeanwhile: [span('2026-12-15', '2026-12-18', 2), span('2026-12-01', '2026-12-11', 1)],
      });
    await open('/requests');
    expect(main()).toMatch(/from 15 December.*send 2 signed.*from 1 December.*send 1 signed/);
  });

  it('says nothing otherwise', async () => {
    answers['GET session'] = ofPractice({});
    answers[LIST] = () => Response.json({ requests: [], endedMeanwhile: [] });
    await open('/requests');
    expect(main()).not.toContain('suspended');
  });
});

describe('the Super Admin', () => {
  it('sees in the list since when, and goes to the page of the practice', async () => {
    const practice = {
      ...{ id: PRACTICE, name: NAME, abn: '47999999901', check: 'CHECKED', checks: [] },
      ...{ changedSinceCheck: false, switchedOn: [] },
      suspendedSince: '2026-12-10T01:00:00Z',
      newRequestsStoppedSince: '2026-12-11T01:00:00Z',
    };
    answers['GET practices'] = () => Response.json({ practices: [practice] });
    await open('/practices');
    expect(main()).toMatch(/Suspended since 10 December 2026/);
    expect(main()).toMatch(/New requests stopped since 11 December 2026/);
    fireEvent.click(screen.getByRole('link', { name: `Suspend or stop ${NAME}` }));
    await pass(0);
    expect(heading()).toBe('Suspend or stop a practice');
  });

  it('reads what happens, gives a reason and presses the name of the practice', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    expect(heading()).toBe('Suspend this practice?');
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe(NAME);
    expect(main()).toContain('47 999 999 901');
    expect(main()).toContain('New South Wales');
    expect(main()).toContain('It has 3 open Requests. 2 people belong to it.');
    expect(main()).toContain('works for up to 60 seconds');
    expect(main()).toContain('No names of patients');

    answers[SUSPEND] = problem(422, 'reason-missing');
    await press(`Suspend ${NAME}`);
    expect(main()).toContain('Write down why.');
    expect(document.activeElement).toBe(screen.getByLabelText('Reason'));

    // It is kept while somebody looks at the page before.
    typeReason('Invented  reason\nof two lines');
    await press('Back without changing anything');
    await press('Suspend it…');
    answers[SUSPEND] = () => didIt(stop({ reason: 'Invented reason of two lines' }));
    await press(`Suspend ${NAME}`);
    expect(sent(SUSPEND).at(-1)).toEqual({ reason: 'Invented  reason\nof two lines' });
    expect(status()).toBe(
      `${NAME} is suspended now. A file link that was just opened works for up to 60 seconds.`,
    );
    expect(main()).toMatch(/Suspended since 10 December 2026.*by Robin Invented/);
    expect(main()).toContain('Reason: Invented reason of two lines');
    // The other one is as it was.
    expect(screen.getByRole('button', { name: 'Stop new requests…' })).toBeDefined();
  });

  it('is told when somebody else had suspended it', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    typeReason('Mine');
    // Also when they gave the same reason.
    answers[SUSPEND] = () => wasSo(stop({ reason: 'Mine' }));
    await press(`Suspend ${NAME}`);
    expect(status()).toBe(words.stops.wasThere);
    expect(main()).toContain('Reason: Mine');
  });

  it.each([
    [true, 'stopNew', 'Stop new requests…', `Stop new requests of ${NAME}`],
    [false, 'suspend', 'Suspend it…', `Suspend ${NAME}`],
  ])('is never told that it is stopped when that is over: %s', async (isNew, _, ask, now) => {
    await open(`/stops/${PRACTICE}`);
    await press(ask);
    typeReason('Mine');
    const kind = isNew ? 'NO_NEW_REQUESTS' : 'SUSPENDED';
    const answer = () => page([stop({ kind, ...over })], { isNew });
    answers[SUSPEND] = answer;
    answers[`POST ${P}/stop-new-requests`] = answer;
    await press(now);
    expect(status()).toBe(words.stops.overAgain);
    expect(button(ask)).not.toBeNull();
  });

  it('is told when it was stopped again since', async () => {
    answers[STOPS] = () => stops(stop({ kind: 'NO_NEW_REQUESTS' }));
    await open(`/stops/${PRACTICE}`);
    await press('Allow new requests again…');
    answers[`POST ${P}/stop-new-requests/end`] = () =>
      didIt(
        stop({ id: 'newer', kind: 'NO_NEW_REQUESTS', reason: 'Newer' }),
        stop({ kind: 'NO_NEW_REQUESTS', ...over }),
      );
    await press(`Allow new requests of ${NAME} again`);
    expect(status()).toBe(words.stops.stoppedAgain);
    expect(main()).toContain('Reason: Newer');
  });

  it('says which one of this kind was the newest on the page', async () => {
    answers[STOPS] = () =>
      stops(
        stop({ id: 'other-kind', kind: 'NO_NEW_REQUESTS', ...over }),
        stop({ id: 'newest', ...over }),
        stop({ id: 'older', ...over }),
      );
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    typeReason('Mine');
    answers[SUSPEND] = problem(409, 'stop-changed');
    await press(`Suspend ${NAME}`);
    expect(sent(SUSPEND)).toEqual([{ reason: 'Mine', seen: 'newest' }]);
    expect(status()).toBe(words.stops.changed);
  });

  it('never sees an old state as if it was so now', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    typeReason('Mine');
    answers[SUSPEND] = () => Promise.reject(new TypeError('failed'));
    await press(`Suspend ${NAME}`);
    // A later answer that is a clear no says nothing about the first one.
    answers[SUSPEND] = problem(422, 'reason-too-long');
    await press(`Suspend ${NAME}`);
    expect(button(words.stops.back)).toBeNull();
    const before = asked.length;
    answers[STOPS] = () => stops(stop({ reason: 'Mine' }));
    await press(words.stops.backUnsure);
    expect(asked.slice(before).map(({ what }) => what)).toContain(STOPS);
    expect(main()).toContain('Reason: Mine');
    expect(main()).not.toContain("It isn't suspended.");
    expect(button('End the suspension…')).not.toBeNull();
  });

  it('goes back to what is there without asking again when nothing was tried', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    const before = asked.length;
    await press(words.stops.back);
    expect(asked.slice(before).filter(({ what }) => what === STOPS)).toEqual([]);
    expect(main()).toContain("It isn't suspended.");
  });

  it('comes to the sign-in page when the session ended before the press', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    typeReason('Mine');
    answers[SUSPEND] = problem(401, 'not-signed-in');
    answers['GET session'] = problem(401, 'not-signed-in');
    await press(`Suspend ${NAME}`);
    expect(heading()).toBe('Sign in');
    expect(main()).not.toContain(NAME);
  });

  it('reads words in the place of a name that nobody knows any more', async () => {
    const nobody = { startedBy: null, endedBy: null };
    answers[STOPS] = () =>
      stops(stop({ kind: 'NO_NEW_REQUESTS', ...nobody }), stop({ id: 'old', ...over, ...nobody }));
    await open(`/stops/${PRACTICE}`);
    expect(main().split(words.stops.unknown)).toHaveLength(4);
    expect(main()).not.toMatch(/null|undefined/);
  });

  it('keeps the reason after a lost answer, and presses again', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Suspend it…');
    typeReason('Mine');
    answers[SUSPEND] = () => Promise.reject(new TypeError('failed'));
    await press(`Suspend ${NAME}`);
    expect(screen.getByRole('alert').textContent).toBe(words.stops.failed);
    // The first one had worked. Nobody can tell whose it was, so the page doesn't say more.
    answers[SUSPEND] = () => wasSo(stop({ reason: 'Mine' }));
    await press(`Suspend ${NAME}`);
    expect(sent(SUSPEND)).toEqual([{ reason: 'Mine' }, { reason: 'Mine' }]);
    expect(status()).toBe(words.stops.wasThere);
    expect(main()).toContain('Reason: Mine');
  });

  it('sees everybody who gets in again before the suspension ends', async () => {
    answers[STOPS] = () => stops(stop());
    const people = answers[`GET ${P}/people`];
    answers[`GET ${P}/people`] = problem(503, 'database-unavailable');
    await open(`/stops/${PRACTICE}`);
    await press('End the suspension…');
    expect(heading()).toBe('End this suspension?');
    // Without the list nobody can answer.
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.queryByRole('button', { name: `End the suspension of ${NAME}` })).toBeNull();
    if (people) {
      answers[`GET ${P}/people`] = people;
    }
    await press('Try again');
    expect(screen.getAllByRole('listitem').map((one) => one.textContent)).toEqual(
      expect.arrayContaining([
        'Kim Invented: Practice Admin',
        'Lee Invented: Staff, invited and not joined yet',
        'Pat RESET: Staff, reset already, and gets in only with the link in the email',
        'Pat RESET_EXPIRED: Staff, reset already, and the link is too old. Nobody gets in with it.',
        'Pat EXPIRED: Staff, invited, and the invitation is too old. Nobody gets in with it.',
      ]),
    );
    expect(links()).toContain('To the people of this practice');

    answers[END] = problem(422, 'resets-not-confirmed');
    await press(`End the suspension of ${NAME}`);
    expect(main()).toContain(words.stops.wrong['resets-not-confirmed']);
    fireEvent.click(screen.getByRole('checkbox'));
    answers[END] = () => didIt(stop(over));
    await press(`End the suspension of ${NAME}`);
    expect(sent(END)).toEqual([
      { stop: STOP, resetsDone: false },
      { stop: STOP, resetsDone: true },
    ]);
    expect(status()).toBe(
      `The suspension of ${NAME} has ended. Everybody there must sign in again.`,
    );
    expect(main()).toContain("It isn't suspended.");
    expect(main()).toMatch(/To 20 December 2026/);
  });

  it('changes nothing with an old page, and sees what is there now', async () => {
    answers[STOPS] = () => stops(stop({ kind: 'NO_NEW_REQUESTS' }));
    await open(`/stops/${PRACTICE}`);
    await press('Allow new requests again…');
    answers[`POST ${P}/stop-new-requests/end`] = problem(409, 'stop-changed');
    answers[STOPS] = () => stops(stop({ kind: 'NO_NEW_REQUESTS', reason: 'Newer' }));
    await press(`Allow new requests of ${NAME} again`);
    expect(status()).toBe(words.stops.changed);
    expect(main()).toContain('Reason: Newer');
  });

  it('stops new Requests with a reason', async () => {
    await open(`/stops/${PRACTICE}`);
    await press('Stop new requests…');
    typeReason('Invented');
    const now = () => didIt(stop({ kind: 'NO_NEW_REQUESTS', reason: 'Invented' }));
    answers[`POST ${P}/stop-new-requests`] = now;
    await press(`Stop new requests of ${NAME}`);
    expect(status()).toBe(`New requests of ${NAME} are stopped now.`);
    expect(main()).toContain("It isn't suspended.");
  });

  it.each([
    ['not-found', 404, words.people.notFound],
    ['database-unavailable', 503, words.stops.loadFailed],
  ])('is told that the page can not be shown: %s', async (code, number, text) => {
    answers[STOPS] = problem(number, code);
    await open(`/stops/${PRACTICE}`);
    expect(screen.getByRole('alert').textContent).toBe(text);
  });
});

/** How many Records arrived another way (Story 5.7). */
describe('the numbers of what arrived another way', () => {
  const words5 = words.stops.arrivals;
  const rows = () =>
    screen
      .queryAllByRole('row')
      .map((row) => [...row.children].map((cell) => cell.textContent).join(': '));
  const title = () => screen.getByRole('heading', { name: words5.heading });

  it('are four, with their sum, and say what they count', async () => {
    answers[ARRIVALS] = () => arrivals(1200, 1, 0, 34);
    await open(`/stops/${PRACTICE}`);
    expect(rows()).toEqual([
      'USB stick: 1,200',
      'Paper: 1',
      'Secure messaging: 0',
      'Another way: 34',
      'Total: 1,235',
    ]);
    expect(main()).toContain(
      'For how many Requests somebody recorded that the record arrived another way. Only Requests that still exist count. Each counts once, with the last way, also when more files came later by upload.',
    );
    expect(screen.getByText('The numbers are there.').getAttribute('aria-live')).toBe('polite');
    expect(title().tagName).toBe('H3');
  });

  it('can be asked for again, and the focus stays at their heading', async () => {
    answers[ARRIVALS] = problem(503, 'database-unavailable');
    await open(`/stops/${PRACTICE}`);
    expect(screen.getAllByRole('alert').map((one) => one.textContent)).toContain(
      words.stops.loadFailed,
    );
    expect(rows()).toEqual([]);
    answers[ARRIVALS] = () => arrivals(0, 2, 0, 0);
    await press(words.stops.again);
    expect(document.activeElement).toBe(title());
    expect(rows()).toContain('Paper: 2');
    expect(main()).not.toContain(words.stops.loadFailed);
    expect(main()).toContain('The numbers are there.');
  });

  it('say that the practice is gone, which nobody can repeat', async () => {
    answers[ARRIVALS] = problem(404, 'not-found');
    await open(`/stops/${PRACTICE}`);
    expect(main()).toContain(words.people.notFound);
    expect(button(words.stops.again)).toBeNull();
    expect(main()).not.toContain(words.stops.loadFailed);
  });
});
