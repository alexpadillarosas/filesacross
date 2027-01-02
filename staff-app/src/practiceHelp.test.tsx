import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { readFileSync } from 'node:fs';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { forgetHelp, keepHelp } from './api/helpEntry';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';

/** The Super Admin acts in a practice, in one tab (Story 6.3). */

const EMAIL = 'robin.invented@clinic.example';
const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const NAME = 'Invented Harbour Practice';
const ENTRY = '0190c1a0-0000-7000-8000-0000000000aa';
const PERSON = '0190c1a0-0000-7000-8000-000000000002';
const P = `practices/${PRACTICE}`;

const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
const nothing = () => new Response(null, { status: 204 });
const unreachable = () => Promise.reject(new TypeError('failed'));
const never = () => new Promise<Response>(() => undefined);
const OURS = nameOfPalette(LAVENDER);
const session = (more: object) => () =>
  Response.json({
    ...{ role: 'SUPER_ADMIN', state: 'SIGNED_IN', email: EMAIL, helpEnded: false },
    ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
    ...more,
  });
const usual = session({});
const helping = (endsInSeconds = 3600, suspended = false) =>
  session({
    helped: { practice: PRACTICE, name: NAME, endsInSeconds, suspended },
    timeZone: 'Australia/Perth',
  });
const ended = session({ helpEnded: true });

const DETAILS = {
  ...{ version: 1, name: NAME, abn: '47999999901', phone: '0255501234', missing: [] },
  check: { version: 1, checked: true, stopped: false, changed: [] },
};

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; help: string | null; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const bar = () => screen.queryByRole('region', { name: 'Acting in a practice' });
const messageOfBar = () => within(bar() ?? document.body).getByRole('alert');
const times = (what: string) => asked.filter((one) => one.what === what).length;
const links = () => screen.queryAllByRole('link').map((link) => link.textContent);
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
/** As in a tab that has pressed "Act in this clinic" before. */
async function openHelping(address: string) {
  keepHelp({ entry: ENTRY, name: NAME });
  answers['GET session'] = helping();
  await open(address);
}

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': usual,
    'GET status': () => Response.json({ status: 'running' }),
    'GET remembered-computers': () => Response.json({ remembered: false, possible: true }),
    'GET practices': () =>
      Response.json({
        practices: [
          {
            ...{ id: PRACTICE, name: NAME, abn: '47999999901', check: 'CHECKED', checks: [] },
            ...{ changedSinceCheck: false, switchedOn: ['TRANSFERS'] },
          },
        ],
      }),
    [`POST ${P}/help`]: () => Response.json({ entry: ENTRY }),
    'DELETE practice-help': nothing,
    'POST practice-help/active': nothing,
    [`GET ${P}/details`]: () => Response.json(DETAILS),
    [`GET ${P}/public-page`]: () =>
      Response.json({
        ...{ version: 0, available: false, on: false, addresses: [], missingChecks: [] },
        ...{ start: 'secure.localhost/p/', now: { name: NAME } },
      }),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const text = await request.text();
    asked.push({
      what,
      help: request.headers.get('FilesAcross-Help'),
      body: text ? JSON.parse(text) : undefined,
    });
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer();
  });
});

afterEach(() => {
  cleanup();
  forgetHelp();
  server.mockReset();
  vi.useRealTimers();
});

describe('acting in a practice', () => {
  it('begins in the list of practices, and every call names the entry from then on', async () => {
    await open('/practices');
    expect(bar()).toBeNull();
    answers['GET session'] = helping();
    await press(`Act in this clinic: ${NAME}`);

    expect(asked.find(({ what }) => what === `POST ${P}/help`)?.help).toBeNull();
    expect(heading()).toBe('Home');
    expect(bar()?.textContent).toContain(
      `${NAME} You act in this practice as FilesAcross support.`,
    );
    expect(document.title).toBe(`Home, ${NAME} - FilesAcross`);
    expect(asked.at(-1)).toMatchObject({ what: 'GET session', help: ENTRY });
    // Nothing that leads to Requests, to the own account or to other practices.
    expect(links()).toEqual(['Practice settings', 'Times and limits', 'People']);
  });

  it.each([
    ['not-found', problem(404, 'not-found'), 'There is no such practice.'],
    ['no answer', unreachable, "The server didn't answer, so nothing has changed here. Try again."],
  ])('says why it did not begin: %s', async (_, answer, text) => {
    answers[`POST ${P}/help`] = answer;
    await open('/practices');
    await press(`Act in this clinic: ${NAME}`);

    expect(screen.getByRole('alert').textContent).toBe(text);
    expect(document.activeElement).toBe(screen.getByRole('alert'));
    expect(bar()).toBeNull();
  });

  it.each([
    '/',
    '/practice',
    '/practice/poster',
    '/practice/history',
    '/settings',
    '/people',
    '/people/history',
    '/security',
    '/requests',
    '/nowhere',
  ])('has its bar at %s, also after an error', async (address) => {
    // Nothing but the session answers.
    answers[`GET ${P}/details`] = unreachable;
    await openHelping(address);
    expect(bar()?.textContent).toContain(NAME);
    answers['GET session'] = unreachable;
    await pass(3000);
    expect(screen.getByRole('status').textContent).toContain('There is a problem');
    expect(bar()?.textContent).toContain(NAME);
  });

  it('has its bar after a reload before the server answers', async () => {
    keepHelp({ entry: ENTRY, name: NAME });
    answers['GET session'] = never;
    await open('/people');
    expect(heading()).toBe('FilesAcross');
    expect(bar()?.textContent).toContain(NAME);
  });

  it.each([
    '/security',
    '/appearance',
    '/practices',
    `/people/${PRACTICE}`,
    `/checks/${PRACTICE}`,
    `/public-pages/${PRACTICE}`,
    '/email-words',
    '/practice-help',
    '/support',
    '/support/problems',
    '/support/log',
    `/support/requests/${PERSON}`,
    '/old-practices',
    '/old-practice-calls',
    '/prepare',
    '/requests',
    '/requests/finished',
    `/requests/${PERSON}`,
  ])('opens no other page: %s', async (address) => {
    await openHelping(address);
    expect(heading()).toBe('Home');
    expect(new Set(asked.map(({ what }) => what))).toEqual(new Set(['GET session']));
  });

  it('shows times in the time zone of the practice', async () => {
    answers[`GET ${P}/team/history`] = () =>
      Response.json({
        more: false,
        changes: [
          {
            ...{ id: '1', kind: 'ROLE_CHANGED', at: '2026-12-24T01:00:00Z', by: 'SUPPORT' },
            ...{ about: 'Kim Invented', values: [{ what: 'ROLE', before: 'STAFF', after: null }] },
          },
        ],
      });
    await openHelping('/people/history');
    expect(screen.getByRole('listitem').textContent).toMatch(
      /24 December 2026.*9:00.am, by FilesAcross support/,
    );
  });

  it('ends with "Leave"', async () => {
    await openHelping('/people');
    answers['GET session'] = usual;
    await press('Leave');

    expect(asked.find(({ what }) => what === 'DELETE practice-help')?.help).toBe(ENTRY);
    expect(heading()).toBe('Practices');
    expect(bar()).toBeNull();
    expect(asked.at(-1)?.help).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('says when leaving did not work', async () => {
    answers['DELETE practice-help'] = unreachable;
    await openHelping('/');
    await press('Leave');
    expect(bar()?.textContent).toContain('You still act in this practice');
    answers['DELETE practice-help'] = problem(403, 'help-ended');
    answers['GET session'] = usual;
    await press('Leave');
    expect(bar()).toBeNull();
  });

  it('still says that leaving failed when the page has loaded meanwhile', async () => {
    let load: (response: Response) => void = () => undefined;
    answers[`GET ${P}/details`] = () => new Promise<Response>((resolve) => (load = resolve));
    answers['DELETE practice-help'] = unreachable;
    await openHelping('/practice');
    expect(screen.queryByLabelText('Listed phone number')).toBeNull();
    await press('Leave');
    const message = messageOfBar();
    expect(message.textContent).toContain('You still act in this practice');
    expect(document.activeElement).toBe(message);

    load(Response.json(DETAILS));
    await pass(0);
    expect(screen.queryByLabelText('Listed phone number')).not.toBeNull();
    expect(messageOfBar()).toBe(message);
    expect(message.textContent).toContain('You still act in this practice');
    expect(document.activeElement).toBe(message);

    // On another page too. There, the keyboard goes on at its beginning.
    act(() => {
      message.blur();
      window.history.pushState(null, '', '/');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await pass(0);
    expect(heading()).toBe('Home');
    expect(bar()?.textContent).toContain('You still act in this practice');
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
  });

  it('leaves the keyboard at "Leave" when the page has loaded meanwhile', async () => {
    let answer: (session: Response) => void = () => undefined;
    await open('/practices');
    answers['GET session'] = () => new Promise<Response>((resolve) => (answer = resolve));
    await press(`Act in this clinic: ${NAME}`);
    const leave = screen.getByRole('button', { name: 'Leave' });
    leave.focus();
    answer(helping()());
    await pass(0);
    expect(heading()).toBe('Home');
    expect(document.activeElement).toBe(leave);
  });

  it('leaves the keyboard at that message when another page takes the place of this one', async () => {
    let load: (response: Response) => void = () => undefined;
    answers['GET session'] = () => new Promise<Response>((resolve) => (load = resolve));
    answers['DELETE practice-help'] = unreachable;
    keepHelp({ entry: ENTRY, name: NAME });
    await open('/');
    expect(heading()).toBe('FilesAcross');
    await press('Leave');
    load(helping()());
    await pass(0);
    expect(heading()).toBe('Home');
    expect(messageOfBar().textContent).toContain('You still act in this practice');
    expect(document.activeElement).toBe(messageOfBar());
  });

  it('asks only once to leave, also when the page is drawn anew meanwhile', async () => {
    let refuse: (error: Error) => void = () => undefined;
    let load: (response: Response) => void = () => undefined;
    answers['GET session'] = () => new Promise<Response>((resolve) => (load = resolve));
    answers['DELETE practice-help'] = () => new Promise<Response>((_, reject) => (refuse = reject));
    keepHelp({ entry: ENTRY, name: NAME });
    await open('/');
    const leave = screen.getByRole('button', { name: 'Leave' });
    // Twice before anything is drawn.
    act(() => {
      leave.click();
      leave.click();
    });
    await pass(0);
    load(helping()());
    await pass(0);
    expect(heading()).toBe('Home');
    await press('Leaving…');
    expect(times('DELETE practice-help')).toBe(1);

    refuse(new TypeError('failed'));
    await pass(0);
    expect(bar()?.textContent).toContain('You still act in this practice');
    answers['DELETE practice-help'] = nothing;
    answers['GET session'] = usual;
    await press('Leave');
    expect(times('DELETE practice-help')).toBe(2);
    expect(bar()).toBeNull();
    expect(heading()).toBe('Practices');
  });

  it('stays in the next practice when leaving the one before ends late', async () => {
    let end: (response: Response) => void = () => undefined;
    answers['DELETE practice-help'] = () => new Promise<Response>((resolve) => (end = resolve));
    await openHelping('/');
    await press('Leave');
    // Over by the clock meanwhile, and then another one begins.
    answers['GET session'] = usual;
    await pass(3_601_000);
    expect(bar()).toBeNull();
    await press('Go on to the practices');
    const next = ENTRY.replace('aa', 'bb');
    answers[`POST ${P}/help`] = () => Response.json({ entry: next });
    answers['GET session'] = helping();
    await press(`Act in this clinic: ${NAME}`);
    expect(screen.getByRole('button', { name: 'Leave' })).not.toBeNull();

    end(nothing());
    await pass(0);
    expect(bar()?.textContent).toContain(NAME);
    expect(sessionStorage.length).toBeGreaterThan(0);
  });

  it('hides everything at the end by the clock, also without the server', async () => {
    await openHelping('/practice');
    answers['GET session'] = helping(4);
    await pass(3000);
    expect(screen.getByLabelText('Name of the practice')).toBeTruthy();
    answers['GET session'] = unreachable;
    await pass(5000);
    expect(screen.queryByLabelText('Name of the practice')).toBeNull();
    expect(heading()).toBe('FilesAcross');

    answers['GET session'] = ended;
    await pass(3000);
    expect(heading()).toBe("You don't act in the practice any more");
    expect(bar()).toBeNull();
    answers['GET session'] = usual;
    await press('Go on to the practices');
    expect(heading()).toBe('Practices');
    expect(asked.at(-1)?.help).toBeNull();
  });

  it('goes on when somebody went on in a copy of this tab', async () => {
    await openHelping('/people/history');
    answers['GET session'] = helping(2);
    await pass(3000);
    answers['GET session'] = helping();
    await pass(4000);
    expect(bar()?.textContent).toContain('You act in this practice');
  });

  it('keeps what was typed when it ended before a change was saved', async () => {
    await openHelping('/practice');
    const field = screen.getByLabelText<HTMLInputElement>('Name of the practice');
    fireEvent.change(field, { target: { value: 'Typed for nothing' } });
    answers[`POST ${P}/details`] = problem(403, 'help-ended');
    answers['GET session'] = ended;
    await press('Save the details');

    expect(screen.getByLabelText<HTMLInputElement>('Name of the practice').value).toBe(
      'Typed for nothing',
    );
    const message = within(bar() ?? document.body).getByRole('alert');
    expect(message.textContent).toContain('Nothing can be saved here now.');
    expect(document.activeElement).toBe(message);
    // Nothing says that it may have worked, and the questions that follow change nothing here.
    expect(screen.queryByText(/may have worked/)).toBeNull();
    await press('Save the details');
    await pass(9000);
    expect(screen.getByLabelText('Name of the practice')).toBeTruthy();
    answers['GET session'] = usual;
    await press('Go on to the practices');
    expect(heading()).toBe('Practices');
    expect(screen.queryByDisplayValue('Typed for nothing')).toBeNull();
  });

  it('keeps what was typed when somebody left in a copy of this tab, but not for ever', async () => {
    await openHelping('/practice');
    fireEvent.change(screen.getByLabelText('Name of the practice'), { target: { value: 'Typed' } });
    answers['GET session'] = helping(30);
    await pass(3000);
    answers['GET session'] = ended;
    await pass(3000);
    expect(screen.getByDisplayValue('Typed')).toBeTruthy();
    expect(bar()?.textContent).toContain("You don't act in this practice any more.");
    await pass(30_000);
    expect(screen.queryByDisplayValue('Typed')).toBeNull();
    expect(heading()).toBe("You don't act in the practice any more");
  });

  it.each([
    [
      'somebody else',
      { role: 'PRACTICE_ADMIN', practice: PERSON, email: 'kim@clinic.example' },
      'Changes of the people',
    ],
    ['a session that misses a step', { state: 'NEW_APP' }, 'Connect a new authenticator app'],
  ])('is forgotten at once with %s', async (_, more, title) => {
    await openHelping('/people/history');
    answers['GET session'] = session({ ...more, helpEnded: true });
    answers[`GET practices/${PERSON}/team/history`] = never;
    answers['POST new-app/open'] = never;
    await pass(3000);
    expect(heading()).toBe(title);
    expect(bar()).toBeNull();
    expect(document.body.textContent).not.toContain(NAME);
    expect(document.title).not.toContain(NAME);
    expect(sessionStorage.length).toBe(0);
    asked = [];
    await pass(6000);
    expect(asked.length).toBeGreaterThan(0);
    expect(asked.every(({ help }) => help === null)).toBe(true);
  });

  it('leaves the entry alone after an answer to a question without one', async () => {
    await openHelping('/practice');
    answers['GET session'] = usual;
    await pass(3000);
    expect(bar()?.textContent).toContain('You act in this practice');
    expect(asked.at(-1)?.help).toBe(ENTRY);
  });

  it('keeps what was typed when an older answer comes after a refusal', async () => {
    await openHelping('/practice');
    fireEvent.change(screen.getByLabelText('Name of the practice'), { target: { value: 'Typed' } });
    // Asked before the change was refused, and answered after that.
    let answerLate: (answer: Response) => void = () => undefined;
    answers['GET session'] = () =>
      new Promise((resolve) => {
        answerLate = resolve;
      });
    await pass(3000);
    const older = answerLate;
    answers[`POST ${P}/details`] = problem(403, 'help-ended');
    await pass(100);
    await press('Save the details');
    const newer = answerLate;
    expect(newer).not.toBe(older);
    older(helping()());
    await pass(0);
    expect(screen.getByDisplayValue('Typed')).toBeTruthy();
    newer(ended());
    await pass(0);
    expect(screen.getByDisplayValue('Typed')).toBeTruthy();
    expect(bar()?.textContent).toContain('Nothing can be saved here now.');
  });

  it('says that it is over on any other page, instead of loading for ever', async () => {
    answers[`GET ${P}/details/history`] = problem(403, 'help-ended');
    await openHelping('/practice');
    answers['GET session'] = ended;
    await pass(3000);
    expect(screen.getByLabelText('Name of the practice')).toBeTruthy();
    fireEvent.click(screen.getByRole('link', { name: 'Changes of the practice settings' }));
    await pass(0);
    expect(heading()).toBe("You don't act in the practice any more");
    expect(screen.queryByText('Loading the changes')).toBeNull();
  });

  it('lets the bar move away where its message would cover the page', async () => {
    await openHelping('/');
    expect(bar()?.className).not.toContain('max-sm:static');
    answers['DELETE practice-help'] = unreachable;
    await press('Leave');
    expect(bar()?.className).toContain('max-sm:static');
    // So it must come into sight.
    expect(document.activeElement).toBe(within(bar() ?? document.body).getByRole('alert'));
  });

  it('ends an entry that nobody waits for any more', async () => {
    let answer: (answer: Response) => void = () => undefined;
    answers[`POST ${P}/help`] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    await open('/practices');
    await press(`Act in this clinic: ${NAME}`);
    // A second press does nothing while the first one waits.
    await press(`Act in this clinic: ${NAME}`);
    expect(times(`POST ${P}/help`)).toBe(1);
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    await pass(0);
    answer(Response.json({ entry: ENTRY }));
    await pass(0);
    expect(heading()).toBe('Home');
    expect(bar()).toBeNull();
    expect(sessionStorage.length).toBe(0);
    expect(asked.find(({ what }) => what === 'DELETE practice-help')?.help).toBe(ENTRY);
  });

  it('offers no other Reply Inbox while the practice is suspended, and says why', async () => {
    const waiting = {
      ...{ id: PERSON, address: 'new@clinic.example', codesSent: 1, codeState: 'TOO_OLD' },
      emailState: 'SENT',
    };
    const inUse = { id: ENTRY, address: 'desk@clinic.example' };
    const now = { ...DETAILS, replyInbox: inUse, newReplyInbox: waiting };
    answers[`GET ${P}/details`] = () => Response.json(now);
    await openHelping('/practice');
    expect(screen.getByLabelText(/^Code/)).toBeTruthy();
    // Suspended a moment ago, so that only the server knew it.
    answers[`POST ${P}/reply-inbox/another-code`] = problem(403, 'practice-suspended');
    await press('Send another code');
    const why =
      "While the practice is suspended, no code can be sent, so the Reply Inbox can't be changed.";
    expect(screen.getAllByRole('alert').map((one) => one.textContent)).toContain(why);

    answers['GET session'] = helping(3600, true);
    await pass(3000);
    expect(screen.getAllByText(why)).toHaveLength(1);
    expect(screen.queryByLabelText(/^Code/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Send another code' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Use another address' })).toBeNull();
    expect(screen.getByText(/desk@clinic.example/)).toBeTruthy();
    // Without a code, giving it up still works, and so does everything else.
    answers[`POST ${P}/reply-inbox/withdraw`] = () =>
      Response.json({ ...DETAILS, replyInbox: inUse });
    await press(words.settings.withdraw);
    expect(screen.queryByText(/new@clinic.example/)?.textContent ?? '').not.toContain('waits');
    expect(screen.getByRole('button', { name: 'Save the details' })).toBeTruthy();
  });

  it('is forgotten when nobody is signed in any more', async () => {
    await openHelping('/people/history');
    answers['GET session'] = problem(401, 'not-signed-in');
    await pass(3000);
    expect(heading()).toBe('Sign in');
    expect(bar()).toBeNull();
    expect(sessionStorage.length).toBe(0);
  });

  it('tells the server at most once a minute that somebody is there', async () => {
    await openHelping('/');
    await pass(120_000);
    // Neither its own questions nor coming back to the tab.
    document.dispatchEvent(new Event('visibilitychange'));
    await pass(0);
    expect(times('POST practice-help/active')).toBe(0);
    for (let second = 0; second < 59; second++) {
      fireEvent.keyDown(document.body, { key: 'a' });
      await pass(1000);
    }
    expect(times('POST practice-help/active')).toBe(1);
    await pass(2000);
    expect(times('POST practice-help/active')).toBe(2);
    await pass(300_000);
    expect(times('POST practice-help/active')).toBe(2);
    fireEvent.pointerDown(document.body);
    await pass(0);
    expect(times('POST practice-help/active')).toBe(3);
    expect(asked.filter(({ what }) => what.endsWith('/active')).at(-1)?.help).toBe(ENTRY);
  });

  it('takes only what a person does for an activity', async () => {
    await openHelping('/');
    // The page scrolls by itself, for example to what has the focus.
    fireEvent.scroll(document);
    fireEvent.focusIn(document.body);
    await pass(60_000);
    expect(times('POST practice-help/active')).toBe(0);
    for (const [count, act] of [
      fireEvent.wheel,
      fireEvent.touchMove,
      fireEvent.pointerDown,
    ].entries()) {
      act(document.body);
      await pass(60_000);
      expect(times('POST practice-help/active')).toBe(count + 1);
    }
  });

  it('offers no change of open Requests', async () => {
    const setting = {
      ...{ setting: 'REQUEST_TO_SIGN', group: 'REQUESTS', unit: 'DAYS', value: 14, standard: 14 },
      ...{ lowest: 1, highest: 60, source: 'STARTING_VALUE', running: 'GIVEN_DEADLINE' },
      ...{ ofPractices: true, openWork: false },
    };
    answers[`GET ${P}/settings`] = () => Response.json({ settings: [setting] });
    answers[`POST ${P}/settings/history`] = () =>
      Response.json({
        more: false,
        changes: [
          {
            ...{ id: '1', at: '2026-12-24T01:00:00Z', support: true, oldValue: 10, newValue: 14 },
            openWork: false,
          },
        ],
      });
    answers[`POST ${P}/settings`] = () =>
      Response.json({ now: { ...setting, value: 20, source: 'PRACTICE' }, everywhere: true });
    await openHelping('/settings');
    expect(heading()).toBe('Times and limits');
    await press('Change: Time to sign a Request');
    expect(screen.queryByLabelText(/open Requests/)).toBeNull();
    expect(screen.getByText(/by FilesAcross support/)).toBeTruthy();
    fireEvent.change(screen.getByLabelText('New time in days'), { target: { value: '20' } });
    await press('Save this value');
    await press('Change: Time to sign a Request');
    expect(screen.queryByLabelText(/open Requests/)).toBeNull();
    expect(asked.find(({ what }) => what === `POST ${P}/settings`)?.body).toMatchObject({
      value: 20,
      openWork: false,
      pressedBy: EMAIL,
    });
  });

  it('resets a Practice Admin only after a call', async () => {
    const person = {
      ...{ id: PERSON, name: 'Kim Invented', email: 'kim@clinic.example', role: 'PRACTICE_ADMIN' },
      ...{ state: 'JOINED', timesSent: 0, resetNeedsCall: true },
    };
    const R = `${P}/people/${PERSON}/reset`;
    const overview = { practiceName: NAME, person, phoneChanged: false };
    answers[`GET ${P}/team`] = () =>
      Response.json({ you: '0190c1a0-0000-7000-8000-000000000009', people: [person] });
    answers[`GET ${R}`] = () => Response.json(overview);
    await openHelping('/people');
    await press('Change or remove: Kim Invented');
    await press('Reset the sign-in');
    expect(heading()).toBe('Reset the sign-in of a Practice Admin');
    // The checks belong to the platform, so the way there is "Leave".
    expect(screen.getByText(/press "Leave" first/)).toBeTruthy();
    expect(links()).toEqual([]);

    answers[`GET ${R}`] = () => Response.json({ ...overview, checkedPhone: '0255501234' });
    await press('Back to the people');
    await press('Change or remove: Kim Invented');
    await press('Reset the sign-in');
    expect(screen.getByRole('button', { name: 'Record the call' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Reset the sign-in' })).toBeNull();
  });
});

describe('what was changed', () => {
  interface Api {
    components: { schemas: Record<string, { enum?: string[] }> };
  }
  const api = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as Api;
  const namesOf = (schema: string) => api.components.schemas[schema]?.enum ?? [];

  it('has words for everything that the server can say', () => {
    expect(Object.keys(words.changes.kind)).toEqual(expect.arrayContaining(namesOf('ChangeKind')));
    expect(Object.keys(words.changes.what)).toEqual(expect.arrayContaining(namesOf('What')));
    expect(Object.keys(words.help.visit)).toEqual(expect.arrayContaining(namesOf('VisitKind')));
    expect(Object.keys(words.help.page)).toEqual(expect.arrayContaining(namesOf('Page')));
    for (const schema of ['ChangeKind', 'What', 'VisitKind', 'Page']) {
      expect(namesOf(schema).length).toBeGreaterThan(3);
    }
  });

  it('is shown to a Practice Admin with who did it, and the old and new values', async () => {
    answers['GET session'] = session({
      ...{ role: 'PRACTICE_ADMIN', practice: PRACTICE, email: 'kim@clinic.example' },
    });
    const change = (id: string, kind: string, more: object) => ({
      ...{ id, kind, at: '2026-12-24T01:00:00Z', values: [] },
      ...more,
    });
    answers[`GET ${P}/details/history`] = () =>
      Response.json({
        more: true,
        changes: [
          change('1', 'PRACTICE_DETAILS_CHANGED', {
            by: 'SUPPORT',
            values: [
              { what: 'PHONE', before: '0255501234' },
              { what: 'STATE', before: 'NSW', after: 'QLD' },
            ],
          }),
          change('2', 'PRACTICE_CHECKS_ENDED', { by: 'PERSON', name: 'Kim Invented' }),
          change('3', 'REPLY_INBOX_CONFIRMED', { by: 'PERSON' }),
          change('4', 'INVITATION_SENT', { by: 'FILESACROSS', about: 'Lee Invented' }),
          change('5', 'INVITATION_SENT', {
            ...{ by: 'SUPPORT', about: 'Lee Invented' },
            values: [{ what: 'EMAIL', after: 'lee@clinic.example' }],
          }),
          change('6', 'EMAIL_CHANGED', {
            ...{ by: 'SUPPORT', about: 'Lee Invented' },
            values: [{ what: 'EMAIL', before: 'lee@clinic.example', after: 'li@clinic.example' }],
          }),
          change('7', 'CODE_SENT_AGAIN', { by: 'SUPPORT' }),
        ],
      });
    await open('/practice');
    fireEvent.click(screen.getByRole('link', { name: 'Changes of the practice settings' }));
    await pass(0);
    const [one, two, three, four, five, six, seven] = screen
      .getAllByRole('listitem')
      .map((row) => row.textContent);
    expect(one).toMatch(/by FilesAcross support/);
    expect(one).toContain('Listed phone number: from (02) 5550 1234 to nothing');
    expect(one).toContain('State or territory: from New South Wales to Queensland');
    expect(two).toMatch(/by Kim Invented/);
    expect(three).toMatch(/by somebody/);
    expect(four).toMatch(/by FilesAcrossAn invitation was sent.About Lee Invented/);
    expect(five).toContain('About Lee InventedSent to lee@clinic.example');
    expect(six).toContain('Email address: from lee@clinic.example to li@clinic.example');
    expect(seven).toContain('Another code for the new Reply Inbox was sent.');
    expect(screen.getByText(/Only the newest 50/)).toBeTruthy();
    expect(bar()).toBeNull();
  });

  it('can be asked for again', async () => {
    answers['GET practice-help/history'] = unreachable;
    await open('/practice-help');
    expect(screen.getByRole('alert').textContent).toContain("can't be shown");
    answers['GET practice-help/history'] = () =>
      Response.json({
        more: false,
        visits: [
          {
            ...{ id: '1', kind: 'PRACTICE_PAGE_SEEN', at: '2026-12-24T01:00:00Z', page: 'RESET' },
            practiceName: NAME,
          },
        ],
      });
    await press('Try again');
    expect(heading()).toBe('Acting in practices');
    expect(screen.getByRole('listitem').textContent).toContain(
      `${NAME}Looked at: The reset of a person`,
    );
  });
});
