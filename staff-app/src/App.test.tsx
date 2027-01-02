import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { LAVENDER_COLOURS, OUR_COLOUR } from '@filesacross/ui-tokens/practiceColour';
import { PrimeReactProvider } from 'primereact/api';
import { readFileSync } from 'node:fs';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import { QrCode } from './shared/QrCode';
import './i18n';
import words from './i18n/en-AU.json';
import { forgetOpenedPage, startOpenedPage } from './shared/openedPage';
import { PRIMEREACT } from './shared/primereact';
import { scanIn, waiting } from './testing/inventedRequests';

const nothing = () => new Response(null, { status: 204 });
const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
/** Of an account that never chose one. */
const OURS = nameOfPalette(LAVENDER);
const PALETTE = { palette: OURS, startPalette: OURS, paletteVersion: 0 };
const MODE = { mode: 'SYSTEM', modeVersion: 0, ...PALETTE };
const running = () => Response.json({ status: 'running' });
const session =
  (state: string, endsInSeconds = 28_800, warnInSeconds = Math.max(0, endsInSeconds - 600)) =>
  () =>
    Response.json({
      role: 'SUPER_ADMIN',
      state,
      ...MODE,
      endsInSeconds,
      warnInSeconds,
    });
const signedIn = session('SIGNED_IN');
const remembered = (answer: boolean) => () => Response.json({ remembered: answer, possible: true });
const signedOut = problem(401, 'not-signed-in');
/** What the people of a practice see of its checks. */
const NOT_CHECKED = { version: 1, checked: false, stopped: false, changed: [] };
/** Of a practice that has no public page yet, in front of a server where they are closed. */
const NO_PUBLIC_PAGE = {
  ...{ version: 0, available: false, on: false, addresses: [], missingChecks: [] },
  ...{ start: 'secure.localhost/p/', now: { name: 'Invented Clinic' } },
};
const never = () => new Promise<Response>(() => undefined);
const unreachable = () => Promise.reject(new TypeError('failed'));

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
type Answer = () => Response | Promise<Response>;
/** What the server says to each question. A test changes it when something happens there. */
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const status = () => screen.getByRole('status').textContent;
/** Some pages have a place for each action, and at most one is filled. */
const reason = () =>
  screen
    .getAllByRole('alert')
    .map((place) => place.textContent)
    .join('');
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const type = (label: string, text: string) => {
  fireEvent.change(screen.getByLabelText(label), { target: { value: text } });
};
const valueOf = (label: string) => screen.getByLabelText<HTMLInputElement>(label).value;
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function open(address: string, state: unknown = null) {
  window.history.replaceState(state, '', address);
  const page = render(
    <StrictMode>
      <PrimeReactProvider value={PRIMEREACT}>
        <BrowserRouter>
          <App />
        </BrowserRouter>
      </PrimeReactProvider>
    </StrictMode>,
  );
  await pass(0);
  return page;
}
const times = (what: string) => asked.filter((one) => one.what === what).length;

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': signedOut,
    'GET status': running,
    'GET remembered-computers': remembered(false),
    'GET passkeys': () => Response.json({ complete: false, passkeys: [] }),
  };
  server.mockImplementation(async (request) => {
    expect(request.url).toMatch(/^http:\/\/app\.localhost\/api\/staff\//);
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

describe('the start', () => {
  it('says "checking" until there is an answer', async () => {
    answers['GET session'] = never;
    await open('/');
    await pass(1000);

    expect(heading()).toBe('FilesAcross');
    expect(status()).toBe('Checking the system');
  });

  it('is the sign-in page without a session, at any address', async () => {
    await open('/practices/1');

    expect(heading()).toBe('Sign in');
    expect(document.title).toBe('Sign in - FilesAcross');
    expect(window.location.pathname).toBe('/');
    expect(status()).toBe('');
    expect(screen.queryByText(/forgot|create|register/i)).toBeNull();
    // Only a person can help with a lost password, never an email from here.
    expect(screen.getByText(/ask a Practice Admin of your practice/).textContent).toMatch(
      /can't be done by email from here/,
    );
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.getAllByRole('button').map((button) => button.textContent)).not.toContainEqual(
      expect.stringMatching(/reset|password\b.*link/i),
    );
  });

  it('is the home page with a session', async () => {
    answers['GET session'] = signedIn;
    await open('/');

    expect(heading()).toBe('Home');
    expect(screen.getByRole('button', { name: 'Sign out' })).toBeTruthy();
  });

  it.each<[string, Answer]>([
    ['the database is down', problem(503, 'database-unavailable')],
    ['the server is unreachable', unreachable],
    ['the proxy answers instead', () => new Response('Bad', { status: 502 })],
    ['a page comes back', () => new Response('<html></html>')],
    ['the answer is empty', nothing],
  ])('says that there is a problem when %s', async (_, answer) => {
    answers['GET session'] = answer;
    await open('/');
    await pass(4000);

    expect(status()).toMatch(/^There is a problem/);
    expect(heading()).toBe('FilesAcross');
  });

  it.each<[string, Answer]>([
    ['the database is down', problem(503, 'database-unavailable')],
    ['the server is unreachable', unreachable],
    ['the status is unknown', () => Response.json({ status: 'stopping' })],
  ])('keeps what was typed when %s, and notices the end', async (_, answer) => {
    await open('/');
    type('Email address', 'robin@clinic.example');
    answers['GET status'] = answer;
    await pass(3000);
    expect(status()).toMatch(/^There is a problem/);

    answers['GET status'] = running;
    await pass(3000);
    expect(status()).toBe('');
    expect(valueOf('Email address')).toBe('robin@clinic.example');
  });

  it('stops asking once it is closed', async () => {
    const { unmount } = await open('/');
    unmount();
    const before = asked.length;
    await pass(60_000);

    expect(asked).toHaveLength(before);
  });
});

describe('signing in', () => {
  async function fillIn() {
    await open('/');
    type('Email address', 'robin@clinic.example');
    type('Password', 'an invented password');
    type('6-digit code', '123 456');
  }

  it('opens the home page', async () => {
    await fillIn();
    answers['POST session'] = nothing;
    answers['GET session'] = signedIn;
    await press('Sign in');

    expect(heading()).toBe('Home');
    expect(document.activeElement?.textContent).toBe('Home');
    expect(asked.find(({ what }) => what === 'POST session')?.body).toEqual({
      email: 'robin@clinic.example',
      password: 'an invented password',
      code: '123456',
      remember: false,
    });
  });

  it('opens the home page although an older answer about the server arrives at the same moment', async () => {
    await fillIn();
    let sayRunning: (answer: Response) => void = () => undefined;
    answers['GET status'] = () =>
      new Promise((resolve) => {
        sayRunning = resolve;
      });
    await pass(3000);
    let sayYes: (answer: Response) => void = () => undefined;
    answers['POST session'] = () =>
      new Promise((resolve) => {
        sayYes = resolve;
      });
    await press('Sign in');
    answers['GET session'] = signedIn;
    answers['GET status'] = running;
    await act(async () => {
      sayYes(nothing());
      sayRunning(running());
      await vi.advanceTimersByTimeAsync(0);
    });
    await pass(5000);

    expect(heading()).toBe('Home');
  });

  it.each<[string, Answer, RegExp, string]>([
    ['refused', problem(403, 'sign-in-refused'), /^These details can't be used/, ''],
    ['too many', problem(429, 'too-many-tries'), /^There were too many wrong tries/, '123 456'],
    ['the server is down', unreachable, /^There is a problem/, ''],
    ['the database is down', problem(503, 'database-unavailable'), /^There is a problem/, ''],
  ])('says why it did not work: %s', async (_, answer, words, code) => {
    await fillIn();
    answers['POST session'] = answer;
    await press('Sign in');

    expect(reason()).toMatch(words);
    expect(heading()).toBe('Sign in');
    expect(valueOf('Password')).toBe('an invented password');
    expect(valueOf('6-digit code')).toBe(code);
  });

  it.each([
    ['Email address', ' '],
    ['Password', ''],
    ['6-digit code', '12345'],
  ])('sends nothing without a complete field: %s', async (label, typed) => {
    await fillIn();
    type(label, typed);
    await press('Sign in');

    expect(reason()).toMatch(/^Fill in/);
    expect(screen.getByLabelText(label).getAttribute('aria-invalid')).toBe('true');
    expect(times('POST session')).toBe(0);
  });

  it('sends only once at a time', async () => {
    await fillIn();
    answers['POST session'] = never;
    await press('Sign in');
    await press('Signing in…');

    expect(times('POST session')).toBe(1);
  });

  it('shows the password only when asked', async () => {
    await open('/');
    const field = screen.getByLabelText('Password');
    expect(field.getAttribute('type')).toBe('password');
    await press('Show password');
    expect(field.getAttribute('type')).toBe('text');
    await press('Hide password');
    expect(field.getAttribute('type')).toBe('password');
  });
});

describe('a session', () => {
  it('is still asked about when something changed while a question was on its way', async () => {
    answers['GET session'] = never;
    answers['DELETE session'] = nothing;
    await pass(3000);
    await press('Sign out');
    expect(heading()).toBe('Sign in');
    const before = times('GET status');
    await pass(10_000);

    expect(times('GET status')).toBeGreaterThan(before);
  });

  beforeEach(async () => {
    answers['GET session'] = signedIn;
    await open('/');
  });

  it('ends with "Sign out"', async () => {
    answers['DELETE session'] = nothing;
    answers['GET session'] = signedOut;
    await press('Sign out');

    expect(heading()).toBe('Sign in');
  });

  it('is ended with one request, also when the button is pressed twice', async () => {
    answers['DELETE session'] = never;
    await press('Sign out');
    await press('Sign out');

    expect(times('DELETE session')).toBe(1);
  });

  it('that had ended already is no problem', async () => {
    answers['DELETE session'] = signedOut;
    answers['GET session'] = signedOut;
    await press('Sign out');

    expect(heading()).toBe('Sign in');
  });

  it.each<[string, Answer]>([
    ['the server is unreachable', unreachable],
    ['the database is down', problem(503, 'database-unavailable')],
  ])('goes on, and the page says so, when %s', async (_, answer) => {
    answers['DELETE session'] = answer;
    await press('Sign out');

    expect(reason()).toMatch(/^You are still signed in/);
    expect(heading()).toBe('Home');
  });

  it('that ended in another tab is noticed by itself', async () => {
    answers['GET session'] = signedOut;
    await pass(3000);

    expect(heading()).toBe('Sign in');
  });

  it('is not taken for ended when the server has a problem', async () => {
    answers['GET session'] = problem(503, 'database-unavailable');
    await pass(3000);

    expect(heading()).toBe('Home');
    expect(status()).toMatch(/^There is a problem/);
  });

  it('is asked for again before a page from the Back button shows anything', async () => {
    answers['GET session'] = never;
    act(() => {
      window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }));
    });

    expect(heading()).toBe('FilesAcross');
    expect(screen.queryByRole('button', { name: 'Sign out' })).toBeNull();
    await pass(0);
  });
});

it('a sign-in in another tab is noticed on return', async () => {
  await open('/');
  answers['GET session'] = signedIn;
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await pass(0);

  expect(heading()).toBe('Home');
});

describe('setting up', () => {
  const KEY = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  const opened = () => Response.json({ email: 'robin@clinic.example', key: KEY });

  beforeEach(() => {
    answers['POST set-up/open'] = opened;
  });

  it('opens the link once, and removes it from the address', async () => {
    await open('/set-up#invented-link');

    expect(asked).toEqual([{ what: 'POST set-up/open', body: { token: 'invented-link' } }]);
    expect(window.location.href).not.toContain('invented-link');
    expect(screen.getByText('For robin@clinic.example')).toBeTruthy();
    expect(screen.getByText('ABCD EFGH IJKL MNOP QRST UVWX YZ23 4567')).toBeTruthy();
    const picture = screen.getByRole('img', { name: /^QR code/ });
    const expected = render(
      <QrCode
        label={KEY}
        text={`otpauth://totp/FilesAcross:robin%40clinic.example?secret=${KEY}&issuer=FilesAcross`}
      />,
    );
    expect(picture.innerHTML).toBe(expected.container.querySelector('svg')?.innerHTML);
  });

  it('moves to the heading at each step, also when the title stays', async () => {
    answers['POST set-up/open'] = problem(503, 'temporarily-unavailable');
    await open('/set-up#invented-link');
    screen.getByRole('button', { name: 'Try again' }).focus();
    answers['POST set-up/open'] = opened;
    await press('Try again');
    expect(screen.getByText('For robin@clinic.example')).toBeTruthy();
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));

    screen.getByRole('button', { name: 'Finish' }).focus();
    answers['POST set-up/finish'] = problem(403, 'link-refused');
    await press('Finish');
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
  });

  it('sends only one request when the button is pressed twice', async () => {
    await open('/set-up#invented-link');
    answers['POST set-up/finish'] = never;
    await press('Finish');
    await press('Finishing…');

    expect(times('POST set-up/finish')).toBe(1);
  });

  it('says that the account may be ready when a try without an answer used the link', async () => {
    await open('/set-up#invented-link');
    answers['POST set-up/finish'] = unreachable;
    await press('Finish');
    expect(reason()).toMatch(/^There is a problem/);
    answers['POST set-up/finish'] = problem(403, 'link-refused');
    await press('Finish');

    expect(heading()).toBe('Your account may be ready');
    await press('Go to sign in');
    expect(heading()).toBe('Sign in');
  });

  it('asks for the link again after the page was loaded again', async () => {
    await open('/set-up');

    expect(status()).toMatch(/^Open the link from the terminal again/);
    expect(asked).toEqual([]);
  });

  it('finishes the account, and goes on to the recovery codes', async () => {
    await open('/set-up#invented-link');
    type('New password', 'an invented password');
    type('6-digit code', '123 456');
    answers['POST set-up/finish'] = nothing;
    answers['GET session'] = session('SAVE_CODES');
    await press('Finish');

    expect(asked.find(({ what }) => what === 'POST set-up/finish')?.body).toEqual({
      token: 'invented-link',
      password: 'an invented password',
      code: '123456',
    });
    await pass(0);
    expect(heading()).toBe('Save your recovery codes');
  });

  it.each<[string, Answer, RegExp]>([
    ['a short password', problem(422, 'password-too-short'), /at least 12 characters/],
    ['a long password', problem(422, 'password-too-long'), /128 characters at most/],
    ['a wrong code', problem(422, 'wrong-code'), /^This code is wrong/],
    ['no answer', unreachable, /^There is a problem/],
  ])('says why it did not finish: %s', async (_, answer, words) => {
    await open('/set-up#invented-link');
    type('New password', 'invented');
    answers['POST set-up/finish'] = answer;
    await press('Finish');

    expect(reason()).toMatch(words);
    expect(valueOf('New password')).toBe('invented');
    expect(times('POST set-up/open')).toBe(1);
  });

  it('gives a link that can not be used one answer, whenever that is found', async () => {
    const words = /^This link can't be used/;
    answers['POST set-up/open'] = problem(403, 'link-refused');
    const second = await open('/set-up#old-link');
    expect(status()).toMatch(words);
    second.unmount();

    answers['POST set-up/open'] = opened;
    await open('/set-up#invented-link');
    answers['POST set-up/finish'] = problem(403, 'link-refused');
    await press('Finish');
    expect(status()).toMatch(words);
  });

  it('can try again after a problem', async () => {
    answers['POST set-up/open'] = problem(503, 'temporarily-unavailable');
    await open('/set-up#invented-link');
    expect(status()).toMatch(/^There is a problem/);

    answers['POST set-up/open'] = opened;
    await press('Try again');
    expect(screen.getByText('For robin@clinic.example')).toBeTruthy();
  });

  it('takes a newer link in the same tab', async () => {
    answers['POST set-up/open'] = problem(403, 'link-refused');
    await open('/set-up#old-link');
    answers['POST set-up/open'] = opened;
    act(() => {
      window.history.pushState(null, '', '/set-up#new-link');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await pass(0);

    expect(asked.at(-1)?.body).toEqual({ token: 'new-link' });
    expect(screen.getByText('For robin@clinic.example')).toBeTruthy();
  });
});

describe('setting up again after a reset', () => {
  it('opens the link once, removes it from the address, and shows the new app', async () => {
    answers['POST set-up/open'] = () =>
      Response.json({ email: 'lee@clinic.example', key: 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567' });
    await open('/reset#invented-link');
    expect(asked).toEqual([{ what: 'POST set-up/open', body: { token: 'invented-link' } }]);
    expect(window.location.href).not.toContain('invented-link');
    expect(heading()).toBe('Set up your sign-in again');
    expect(screen.getByText('For lee@clinic.example')).toBeTruthy();
    expect(screen.getByRole('img', { name: /^QR code/ })).toBeTruthy();
  });

  it('gives every dead link one answer, and leads to the sign-in page', async () => {
    answers['POST set-up/open'] = problem(403, 'link-refused');
    await open('/reset#old-link');
    expect(status()).toMatch(/^This link can't be used/);
    await press('Go to sign in');
    expect(heading()).toBe('Sign in');
  });

  it('asks for the link again after the page was loaded again', async () => {
    await open('/reset');
    expect(status()).toMatch(/^Open the link in the email/);
  });
});

describe('joining with an invitation', () => {
  const KEY = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
  const person = (practice?: string) => () =>
    Response.json({
      role: 'PRACTICE_ADMIN',
      state: practice ? 'SIGNED_IN' : 'SAVE_CODES',
      practice,
      ...MODE,
      endsInSeconds: 28_800,
      warnInSeconds: 28_200,
    });

  it('sets up the account, and shows nothing before the codes are saved', async () => {
    answers['POST set-up/open'] = () => Response.json({ email: 'kim@clinic.example', key: KEY });
    await open('/join#invented-link');
    expect(window.location.href).not.toContain('invented-link');
    expect(window.location.pathname).toBe('/join');
    expect(heading()).toBe('Join FilesAcross');
    expect(screen.getByText('For kim@clinic.example')).toBeTruthy();

    answers['POST set-up/finish'] = nothing;
    answers['GET session'] = person();
    await press('Finish');
    expect(heading()).toBe('Save your recovery codes');
    expect(times(`GET practices/${PRACTICE}`)).toBe(0);
  });

  it('gives every dead link one answer, without names', async () => {
    answers['POST set-up/open'] = problem(403, 'link-refused');
    await open('/join#old-link');

    expect(status()).toBe(
      "This invitation can't be used. Please ask for a new one. If you have joined already, sign in instead.",
    );
    await press('Go to sign in');
    expect(heading()).toBe('Sign in');
  });

  it('asks for the link again after the page was loaded again', async () => {
    await open('/join');
    expect(status()).toMatch(/^Open the link in your invitation email again/);
  });

  it('leads to the own practice, and to nothing of the Super Admin', async () => {
    answers['GET session'] = person(PRACTICE);
    answers[`GET practices/${PRACTICE}`] = never;
    const first = await open('/');
    expect(screen.getByText('Loading your practice')).toBeTruthy();
    first.unmount();

    answers[`GET practices/${PRACTICE}`] = unreachable;
    await open('/');
    expect(reason()).toMatch(/^Your practice can't be shown/);

    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    await press('Try again');
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('Invented Clinic');
    expect(screen.queryByRole('link', { name: 'Practices' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Account security' })).toBeTruthy();
  });

  it('never shows the name of an earlier practice after a sign-in in another tab', async () => {
    answers['GET session'] = person(PRACTICE);
    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    await open('/');
    expect(screen.getByText('Invented Clinic')).toBeTruthy();

    answers['GET session'] = person('another');
    answers['GET practices/another'] = never;
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await pass(0);
    expect(screen.queryByText('Invented Clinic')).toBeNull();
    expect(screen.getByText('Loading your practice')).toBeTruthy();
  });

  it('ends on the sign-in page when the session has ended', async () => {
    answers['GET session'] = person(PRACTICE);
    answers[`GET practices/${PRACTICE}`] = () => {
      answers['GET session'] = signedOut;
      return signedOut();
    };
    await open('/');
    await pass(0);
    expect(heading()).toBe('Sign in');
  });
});

const wrongInvitation =
  (...wrong: string[]) =>
  () =>
    Response.json(
      { type: 'about:blank', status: 422, code: 'invitation-wrong', wrong },
      { status: 422, headers: { 'Content-Type': 'application/problem+json' } },
    );

describe('the people of a practice', () => {
  const LIST = 'GET practices/1/people';
  const INVITE = 'POST practices/1/invitations';
  const person = (state: string, emailState?: string) => ({
    id: `id-${state}`,
    name: 'Kim Invented',
    email: `${state.toLowerCase()}@clinic.example`,
    role: 'PRACTICE_ADMIN',
    state,
    emailState,
    timesSent: 3,
    resetNeedsCall: true,
  });
  const people =
    (...list: unknown[]) =>
    () =>
      Response.json({ practiceName: 'Invented Clinic', people: list });

  beforeEach(() => {
    answers['GET session'] = signedIn;
    answers[LIST] = people();
  });

  async function fillIn() {
    await open('/people/1');
    await press('Invite a Practice Admin');
    type('Name of the person', 'Kim Invented');
    type('Email address', 'kim@clinic.example');
  }

  it('are one step from the list of practices', async () => {
    answers['GET practices'] = () =>
      Response.json({
        practices: [
          {
            id: '1',
            name: 'Invented Clinic',
            abn: '47999999901',
            check: 'NOT_CHECKED',
            checks: [],
            changedSinceCheck: false,
            switchedOn: [],
          },
        ],
      });
    await open('/practices');
    fireEvent.click(screen.getByRole('link', { name: 'People of Invented Clinic' }));
    await pass(0);

    expect(heading()).toBe('People');
    expect(screen.getByText(/^Nobody belongs to this practice yet/)).toBeTruthy();
  });

  it.each([
    ['JOINED', undefined, 'Joined'],
    ['RESET', 'RETURNED', 'Sign-in reset, waiting for the personEmail: came back'],
    ['RESET_EXPIRED', 'SENT', 'Sign-in reset, and the link is too oldEmail: sent'],
    ['WAITING', 'NOT_SENT', 'Invited, waiting for the personEmail: not sent yet'],
    ['WAITING', 'TRYING_AGAIN', 'Invited, waiting for the personEmail: not sent yet, trying again'],
    ['WAITING', 'SENT', 'Invited, waiting for the personEmail: sent'],
    ['WAITING', 'DELIVERED', 'Invited, waiting for the personEmail: delivered'],
    ['WAITING', 'DELAYED', 'Invited, waiting for the personEmail: delayed'],
    ['WAITING', 'RETURNED', 'Invited, waiting for the personEmail: came back'],
    ['WAITING', 'NO_MAILBOX', 'Invited, waiting for the personEmail: came back, no such mailbox'],
    ['WAITING', 'COMPLAINT', 'Invited, waiting for the personEmail: marked as spam'],
    ['WAITING', 'FAILED', 'Invited, waiting for the personEmail: could not be sent'],
    ['EXPIRED', 'SENT', 'The invitation is too oldEmail: sent'],
    ['EXPIRED', undefined, 'The invitation is too old'],
  ])('are shown with the state %s and the email %s', async (state, emailState, words) => {
    const L = 'Send another link';
    answers[LIST] = people(person(state, emailState));
    await open('/people/1');

    expect(screen.getByRole('listitem').textContent).toBe(
      `Kim Invented${state.toLowerCase()}@clinic.examplePractice Admin${words}` +
        `${
          { JOINED: 'Reset the sign-in', RESET: L, RESET_EXPIRED: L }[state] ??
          'Send again or cancel'
        }: Kim Invented`,
    );
  });

  it.each([
    ['WAITING', 'RETURNED', /the address may be right/],
    ['WAITING', 'NO_MAILBOX', /no such mailbox. Correct the address/],
    ['WAITING', 'COMPLAINT', /marked the email as spam/],
    ['WAITING', 'DELIVERED', /spam folder/],
    ['EXPIRED', 'SENT', /doesn't work any more/],
    ['EXPIRED', undefined, /doesn't work any more/],
    ['EXPIRED', 'NO_MAILBOX', /Correct the address/],
    ['EXPIRED', 'NOT_TRIED', /didn't try to deliver this email. Check the address/],
  ])('have advice that fits the state %s and the email %s', async (state, emailState, words) => {
    answers[LIST] = people(person(state, emailState));
    await open('/people/1');
    await press('Send again or cancel: Kim Invented');
    expect(screen.getByText(words)).toBeTruthy();
  });

  it('can be asked for again when no answer came', async () => {
    answers[LIST] = never;
    const first = await open('/people/1');
    expect(screen.getByText('Loading the people')).toBeTruthy();
    first.unmount();

    answers[LIST] = unreachable;
    await open('/people/1');
    expect(reason()).toMatch(/^The people can't be shown/);

    answers[LIST] = people(person('JOINED'));
    await press('Try again');
    expect(screen.getByText('Kim Invented')).toBeTruthy();
  });

  it('are not there for an unknown practice', async () => {
    answers[LIST] = problem(404, 'not-found');
    await open('/people/1');
    expect(reason()).toBe('There is no such practice.');
  });

  it.each(['PRACTICE_ADMIN', 'STAFF'])('are not offered to the role %s', async (role) => {
    answers['GET session'] = () =>
      Response.json({
        role,
        state: 'SIGNED_IN',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    await open('/people/1');
    expect(heading()).toBe('Home');
    expect(times(LIST)).toBe(0);
  });

  it('are invited with a name and an address', async () => {
    await fillIn();
    expect(heading()).toBe('Invite a Practice Admin');
    answers[INVITE] = () => Response.json(person('WAITING'));
    answers[LIST] = people(person('WAITING'));
    await press('Send the invitation');

    expect(bodyOf(INVITE)).toEqual({
      form: expect.any(String) as string,
      name: 'Kim Invented',
      email: 'kim@clinic.example',
    });
    expect(heading()).toBe('People');
    expect(status()).toBe('The invitation for kim@clinic.example is on its way.');
    expect(screen.getByText('Invited, waiting for the person')).toBeTruthy();
  });

  it.each([
    ['NAME_MISSING', 'Name of the person', /Fill in the name/],
    ['NAME_TOO_LONG', 'Name of the person', /too long/],
    ['EMAIL_WRONG', 'Email address', /not a complete email address/],
    ['email-taken', 'Email address', /One address belongs to one practice/],
  ])('say beside the field why nobody was invited: %s', async (reasonCode, label, words) => {
    await fillIn();
    answers[INVITE] =
      reasonCode === 'email-taken' ? problem(409, reasonCode) : wrongInvitation(reasonCode);
    await press('Send the invitation');

    const field = screen.getByLabelText(label);
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(field);
    expect(screen.getByText(words)).toBeTruthy();
    expect(valueOf('Email address')).toBe('kim@clinic.example');
  });

  it('are invited once, also after a lost answer', async () => {
    await fillIn();
    answers[INVITE] = unreachable;
    await press('Send the invitation');
    expect(reason()).toMatch(/this form never invites anybody twice/);
    const first = bodyOf(INVITE);

    answers[INVITE] = problem(409, 'form-used');
    await press('Send the invitation');
    expect(bodyOf(INVITE)).toEqual(first);
    expect(reason()).toMatch(/^An earlier try had worked/);
    await press('Back to the people');
    expect(heading()).toBe('People');
  });

  it('get a new link at a corrected address', async () => {
    answers[LIST] = people(person('WAITING', 'NO_MAILBOX'));
    await open('/people/1');
    await press('Send again or cancel: Kim Invented');
    expect(heading()).toBe('Change an invitation');
    expect(screen.getByText(/^The email came back, because there is no such mailbox/)).toBeTruthy();
    expect(valueOf('Email address')).toBe('waiting@clinic.example');

    type('Email address', 'taken@clinic.example');
    answers['POST invitations/id-WAITING/send-again'] = problem(409, 'email-taken');
    await press('Send again');
    expect(screen.getByText(/One address belongs to one practice/)).toBeTruthy();

    answers['POST invitations/id-WAITING/send-again'] = problem(409, 'form-used');
    await press('Send again');
    expect(reason()).toMatch(/^This invitation was sent to another address since/);

    type('Email address', 'right@clinic.example');
    answers['POST invitations/id-WAITING/send-again'] = () => Response.json(person('WAITING'));
    answers[LIST] = people(person('WAITING'));
    await press('Send again');
    expect(bodyOf('POST invitations/id-WAITING/send-again')).toEqual({
      email: 'right@clinic.example',
      timesSent: 3,
    });
    expect(status()).toBe('The invitation for right@clinic.example is on its way.');
  });

  it('are not invited any more after a cancellation', async () => {
    answers[LIST] = people(person('WAITING'));
    await open('/people/1');
    await press('Send again or cancel: Kim Invented');
    answers['DELETE invitations/id-WAITING'] = unreachable;
    await press('Cancel this invitation');
    expect(reason()).toMatch(/no answer came/);

    answers['DELETE invitations/id-WAITING'] = problem(409, 'invitation-ended');
    await press('Cancel this invitation');
    expect(reason()).toMatch(/^This invitation has ended/);

    answers['DELETE invitations/id-WAITING'] = nothing;
    answers[LIST] = people();
    await press('Cancel this invitation');
    expect(status()).toBe('The invitation for Kim Invented is cancelled.');
    expect(screen.queryAllByRole('listitem')).toHaveLength(0);
  });

  it.each([
    ['the list', LIST, []],
    ['an invitation', INVITE, ['Invite a Practice Admin', 'Send the invitation']],
    [
      'sending again',
      'POST invitations/id-WAITING/send-again',
      ['Send again or cancel: Kim Invented', 'Send again'],
    ],
    [
      'a cancellation',
      'DELETE invitations/id-WAITING',
      ['Send again or cancel: Kim Invented', 'Cancel this invitation'],
    ],
  ])('are hidden when the session ended before %s', async (_, what, buttons) => {
    answers[LIST] = people(person('WAITING'));
    answers[what] = () => {
      answers['GET session'] = signedOut;
      return signedOut();
    };
    await open('/people/1');
    for (const name of buttons) {
      await press(name);
    }
    await pass(0);
    expect(heading()).toBe('Sign in');
  });
});

describe('the reset of a Practice Admin', () => {
  const LIST = 'GET practices/1/people';
  const OVERVIEW = 'GET practices/1/people/kim/reset';
  const CALL = 'POST practices/1/people/kim/reset/call';
  const RESET = 'POST practices/1/people/kim/reset';
  const kim = {
    id: 'kim',
    name: 'Kim Invented',
    email: 'kim@clinic.example',
    role: 'PRACTICE_ADMIN',
    state: 'JOINED',
    timesSent: 0,
    resetNeedsCall: true,
  };
  const kimReset = { ...kim, state: 'RESET', emailState: 'NOT_SENT', timesSent: 1 };
  const overview =
    (more: object = {}) =>
    () =>
      Response.json({
        practiceName: 'Invented Clinic',
        person: kim,
        checkedPhone: '0255501234',
        phoneChanged: false,
        ...more,
      });
  const called = overview({ callCountsUntil: '2027-01-15T03:30:00Z' });
  const wrongCall = (...wrong: string[]) =>
    Response.json(
      { type: 'about:blank', status: 422, code: 'call-wrong', wrong },
      { status: 422, headers: { 'Content-Type': 'application/problem+json' } },
    );
  const NUMBER = 'Number that you called';
  const TICK = 'Somebody at the practice confirmed that this person needs the reset';

  beforeEach(() => {
    answers['GET session'] = signedIn;
    answers[LIST] = () => Response.json({ practiceName: 'Invented Clinic', people: [kim] });
    answers[OVERVIEW] = overview();
  });
  async function openReset() {
    await open('/people/1');
    await press('Reset the sign-in: Kim Invented');
    expect(heading()).toBe('Reset the sign-in of a Practice Admin');
  }

  it('needs a recorded call first, then a second press', async () => {
    await openReset();
    expect(times(OVERVIEW)).toBeLessThanOrEqual(2);
    expect(screen.getByText(/call \(02\) 5550 1234/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Reset the sign-in' })).toBeNull();

    type(NUMBER, '02 5550 1234');
    fireEvent.click(screen.getByLabelText(TICK));
    answers[CALL] = called;
    await press('Record the call');
    expect(bodyOf(CALL)).toEqual({ numberCalled: '02 5550 1234', confirmed: true });
    expect(document.activeElement?.textContent).toMatch(/^The call is recorded/);
    expect(times(RESET)).toBe(0);

    answers[RESET] = () => Response.json(kimReset);
    await press('Reset the sign-in');
    expect(bodyOf(RESET)).toEqual({ timesSent: 0, open: false });
    expect(heading()).toBe('People');
    expect(status()).toMatch(/^The sign-in of Kim Invented is reset/);
  });

  it('names everything wrong in the call together, and goes to the first', async () => {
    await openReset();
    answers[CALL] = () => wrongCall('NUMBER_WRONG', 'NOT_CONFIRMED');
    await press('Record the call');
    expect(document.activeElement).toBe(screen.getByLabelText(NUMBER));
    expect(screen.getByLabelText(TICK).getAttribute('aria-invalid')).toBe('true');

    answers[CALL] = () => wrongCall('NOT_CONFIRMED');
    await press('Record the call');
    expect(document.activeElement).toBe(screen.getByLabelText(TICK));
  });

  it('shows the number that is checked now, and keeps what was typed', async () => {
    await openReset();
    type(NUMBER, '02 5550 1234');
    answers[OVERVIEW] = overview({ checkedPhone: '0255505678' });
    answers[CALL] = () => wrongCall('NUMBER_DIFFERENT');
    await press('Record the call');
    await pass(0);
    expect(screen.getByText(/call \(02\) 5550 5678/)).toBeTruthy();
    expect(screen.getByText(/so the call proves nothing/)).toBeTruthy();
    expect(valueOf(NUMBER)).toBe('02 5550 1234');
  });

  it('keeps the form when no answer came', async () => {
    await openReset();
    type(NUMBER, '02 5550 1234');
    answers[CALL] = unreachable;
    await press('Record the call');
    expect(reason()).toMatch(/There is a problem/);
    expect(valueOf(NUMBER)).toBe('02 5550 1234');
  });

  it('is not possible without a checked number', async () => {
    answers[OVERVIEW] = overview({ checkedPhone: undefined });
    await openReset();
    expect(screen.getByText(/has no checked phone number/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Go to the checks of this practice' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: /Record|Reset/ })).toBeNull();
  });

  it.each([
    ['call-needed', /no recorded call counts now/, true],
    ['number-not-checked', /has no checked phone number/, false],
  ])('asks for a call again when the server says %s', async (code, words, form) => {
    answers[OVERVIEW] = called;
    await openReset();
    answers[OVERVIEW] = overview(form ? {} : { checkedPhone: undefined });
    answers[RESET] = problem(409, code);
    await press('Reset the sign-in');
    await pass(0);
    expect(reason()).toMatch(words);
    expect(screen.queryByLabelText(NUMBER) !== null).toBe(form);
    expect(screen.queryByRole('button', { name: 'Reset the sign-in' })).toBeNull();
  });

  it('can be asked for again when no answer came', async () => {
    answers[OVERVIEW] = unreachable;
    await openReset();
    expect(reason()).toMatch(/server didn't answer/);
    answers[OVERVIEW] = overview();
    await press('Try again');
    expect(screen.getByLabelText(NUMBER)).toBeTruthy();
  });

  it('warns when the practice has another number by now, and calls the checked one', async () => {
    answers[OVERVIEW] = overview({ phoneChanged: true });
    await openReset();
    expect(screen.getByText(/can be a sign that somebody has taken over/)).toBeTruthy();
    expect(screen.getByText(/call \(02\) 5550 1234/)).toBeTruthy();
    answers[CALL] = overview({ phoneChanged: true, callCountsUntil: '2027-01-15T03:30:00Z' });
    await press('Record the call');
    expect(screen.getByText(/can be a sign that somebody has taken over/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Reset the sign-in' })).toBeTruthy();
  });

  it('says nothing about the number while it is the checked one', async () => {
    await openReset();
    expect(screen.queryByText(/taken over/)).toBeNull();
  });

  it('can load again also when something is shown, and keeps what must be done', async () => {
    answers[OVERVIEW] = called;
    await openReset();
    answers[OVERVIEW] = unreachable;
    answers[RESET] = problem(409, 'call-needed');
    await press('Reset the sign-in');
    await pass(0);
    expect(screen.getByLabelText(NUMBER)).toBeTruthy();
    expect(reason()).toMatch(/no recorded call counts now.*may be out of date/);

    answers[OVERVIEW] = overview({ checkedPhone: '0255505678' });
    await press('Try again');
    await pass(0);
    expect(reason()).toMatch(/no recorded call counts now/);
    expect(reason()).not.toMatch(/out of date/);
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    expect(screen.getByText(/call \(02\) 5550 5678/)).toBeTruthy();
    expect(document.activeElement).not.toBe(document.body);
  });

  it('says that no number is checked any more when the call is recorded', async () => {
    await openReset();
    answers[CALL] = problem(409, 'number-not-checked');
    await press('Record the call');
    expect(reason()).toMatch(/has no checked phone number/);
    expect(screen.getByRole('link', { name: 'Go to the checks of this practice' })).toBeTruthy();
    expect(screen.getAllByRole('button').map((one) => one.textContent)).toEqual([
      'Back to the people',
    ]);
  });

  it.each([
    [OVERVIEW, 'not-found', 404, /doesn't belong to the practice any more/],
    [OVERVIEW, 'not-allowed', 403, /is Staff, and was no Practice Admin within the last 7 days/],
    [CALL, 'not-found', 404, /doesn't belong to the practice any more/],
    [CALL, 'not-allowed', 403, /is Staff, and was no Practice Admin within the last 7 days/],
  ])('leaves only the way back: %s says %s', async (what, code, number, words) => {
    if (what === OVERVIEW) {
      answers[OVERVIEW] = problem(number, code);
    }
    await openReset();
    if (what === CALL) {
      answers[CALL] = problem(number, code);
      await press('Record the call');
    }
    expect(reason()).toMatch(words);
    expect(screen.queryByLabelText(NUMBER)).toBeNull();
    expect(screen.getAllByRole('button').map((one) => one.textContent)).toEqual([
      'Back to the people',
    ]);
    await press('Back to the people');
    expect(heading()).toBe('People');
  });

  it.each([
    ['NO_MAILBOX', /no such mailbox.*Invite another Practice Admin at the right address/],
    ['COMPLAINT', /marked as spam.*Invite another Practice Admin at the right address/],
  ])('sends no other link where none can arrive: %s', async (emailState, words) => {
    const person = { ...kimReset, emailState };
    answers[LIST] = () => Response.json({ practiceName: 'Invented Clinic', people: [person] });
    answers[OVERVIEW] = overview({ person });
    await open('/people/1');
    await press('See what can be done: Kim Invented');
    expect(screen.getByText(words)).toBeTruthy();
    expect(screen.queryByLabelText(NUMBER)).toBeNull();
    expect(screen.queryByRole('button', { name: /link|Record/ })).toBeNull();
  });

  it('says what the Super Admin can do when the server finds the address hopeless', async () => {
    answers[OVERVIEW] = overview({
      person: kimReset,
      callCountsUntil: '2027-01-15T03:30:00Z',
    });
    await openReset();
    answers[RESET] = problem(409, 'address-hopeless');
    await press('Send another link');
    expect(reason()).toMatch(/Invite another Practice Admin at the right address/);
    expect(screen.queryByRole('button', { name: 'Send another link' })).toBeNull();
  });

  it('says first that the open invitations of the person are cancelled', async () => {
    answers[OVERVIEW] = called;
    await openReset();
    expect(screen.getByText(/^Invitations that this person was the last to send/)).toBeTruthy();
  });

  it('is offered for Staff who were a Practice Admin a short time ago', async () => {
    const person = { ...kim, role: 'STAFF' };
    answers[LIST] = () => Response.json({ practiceName: 'Invented Clinic', people: [person] });
    answers[OVERVIEW] = overview({ person });
    await openReset();
    expect(screen.getByLabelText(NUMBER)).toBeTruthy();
  });

  it('is not offered for Staff', async () => {
    answers[LIST] = () =>
      Response.json({
        practiceName: 'Invented Clinic',
        people: [{ ...kim, role: 'STAFF', resetNeedsCall: false }],
      });
    await open('/people/1');
    expect(screen.queryByRole('button', { name: /Kim Invented/ })).toBeNull();
  });

  it.each([
    [OVERVIEW, []],
    [CALL, ['Record the call']],
    [RESET, ['Reset the sign-in']],
  ])('is hidden when the session ended before %s', async (what, buttons) => {
    if (what === RESET) {
      answers[OVERVIEW] = called;
    }
    answers[what] = () => {
      answers['GET session'] = signedOut;
      return signedOut();
    };
    await open('/people/1');
    await press('Reset the sign-in: Kim Invented');
    for (const name of buttons) {
      await press(name);
    }
    await pass(0);
    expect(heading()).toBe('Sign in');
  });
});

describe('changing the password', () => {
  const CHANGE = 'POST password';
  async function fillIn() {
    answers['GET session'] = () =>
      Response.json({
        role: 'STAFF',
        state: 'SIGNED_IN',
        email: 'robin@clinic.example',
        practice: '1',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    await open('/security');
    await press('Change my password');
    type('Password that you use now', 'an invented password');
    type('New password', 'another invented password');
    type('6-digit code', '123 456');
  }

  it('says that it is done, and that the other sessions ended', async () => {
    await fillIn();
    expect(heading()).toBe('Change your password');
    answers[CHANGE] = nothing;
    await press('Change my password');
    expect(bodyOf(CHANGE)).toEqual({
      password: 'an invented password',
      code: '123456',
      newPassword: 'another invented password',
    });
    expect(heading()).toBe('Account security');
    expect(status()).toBe('Your password is changed, and all your other sessions have ended.');
    await press('Change my password');
    expect(valueOf('Password that you use now')).toBe('');
    expect(status()).toBe('');
  });

  it('names the account for password managers', async () => {
    await fillIn();
    const name = document.querySelector<HTMLInputElement>('input[autocomplete="username"]');
    expect(name?.value).toBe('robin@clinic.example');
    expect(name?.hidden).toBe(true);
  });

  it('refuses the same password at its field, and needs another code', async () => {
    await fillIn();
    answers[CHANGE] = problem(422, 'password-same');
    await press('Change my password');
    const field = screen.getByLabelText('New password');
    expect(document.activeElement).toBe(field);
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByText(/^This is the password that you use now/)).toBeTruthy();
    expect(reason()).toBe('');
    expect(valueOf('6-digit code')).toBe('');
  });

  it('says when it can be changed again after too many times', async () => {
    await fillIn();
    answers[CHANGE] = () =>
      Response.json(
        {
          type: 'about:blank',
          status: 429,
          code: 'password-limit',
          nextAt: '2027-01-15T03:29:01.25Z',
        },
        { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
      );
    await press('Change my password');
    expect(reason()).toMatch(/too often within 24 hours\. You can .* on 15 January 2027\.$/);
  });

  it('says in the usual place that the password or the code was refused', async () => {
    await fillIn();
    answers[CHANGE] = problem(403, 'sign-in-refused');
    await press('Change my password');
    expect(reason()).toBe(
      "The password or the code can't be used. Check both, and use the next code that your app shows. After several wrong tries, this stays closed for a while, also with the right details.",
    );
    expect(valueOf('New password')).toBe('another invented password');
    expect(valueOf('6-digit code')).toBe('');
  });

  it.each<[string, Answer, RegExp, string]>([
    ['too many', problem(429, 'too-many-tries'), /too many wrong tries/, '123 456'],
    ['too short', problem(422, 'password-too-short'), /too short/, '123 456'],
    ['too long', problem(422, 'password-too-long'), /too long/, '123 456'],
    ['no answer', unreachable, /may have changed although no answer came/, ''],
  ])('says why it did not work: %s', async (_, answer, words, code) => {
    await fillIn();
    answers[CHANGE] = answer;
    await press('Change my password');
    expect(heading()).toBe('Change your password');
    expect(document.body.textContent).toMatch(words);
    expect(valueOf('New password')).toBe('another invented password');
    expect(valueOf('6-digit code')).toBe(code);
  });

  it.each(['Password that you use now', 'New password', '6-digit code'])(
    'sends nothing without a complete field: %s',
    async (label) => {
      await fillIn();
      type(label, '');
      await press('Change my password');
      expect(reason()).toMatch(/^Fill in both passwords/);
      expect(screen.getByLabelText(label).getAttribute('aria-invalid')).toBe('true');
      expect(times(CHANGE)).toBe(0);
    },
  );

  it('leads to the sign-in page after the end', async () => {
    await fillIn();
    answers[CHANGE] = signedOut;
    answers['GET session'] = signedOut;
    await press('Change my password');
    await pass(0);
    expect(heading()).toBe('Sign in');
  });
});

describe('the people of the own practice', () => {
  const LIST = 'GET practices/1/team';
  const INVITE = 'POST practices/1/team/invitations';
  const SEND_AGAIN = 'POST practices/1/team/invitations/kim/send-again';
  const CANCEL = 'DELETE practices/1/team/invitations/kim';
  const ROLE = 'POST practices/1/team/people/lee/role';
  const REMOVE = 'DELETE practices/1/team/people/lee';
  const RESET = 'POST practices/1/team/people/lee/reset';
  const as = (role: string) => () =>
    Response.json({
      role,
      state: 'SIGNED_IN',
      practice: '1',
      ...MODE,
      endsInSeconds: 28_800,
      warnInSeconds: 28_200,
    });
  const joined = (id: string, name: string, role: string) => ({
    id,
    name,
    email: `${id}@clinic.example`,
    role,
    state: 'JOINED',
    timesSent: 0,
    resetNeedsCall: role === 'PRACTICE_ADMIN',
  });
  const you = joined('robin', 'Robin Invented', 'PRACTICE_ADMIN');
  const lee = joined('lee', 'Lee Invented', 'STAFF');
  const kim = {
    ...joined('kim', 'Kim Invented', 'STAFF'),
    state: 'WAITING',
    emailState: 'SENT',
    timesSent: 1,
  };
  const team =
    (...people: object[]) =>
    () =>
      Response.json({ you: 'robin', people });
  const items = () => screen.getAllByRole('listitem').map((item) => item.textContent);

  beforeEach(() => {
    answers['GET session'] = as('PRACTICE_ADMIN');
    answers['GET practices/1'] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    answers[LIST] = team(kim, lee, you);
  });

  it('are one step from Home for the Practice Admin only', async () => {
    const page = await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'People' }));
    await pass(0);
    expect(heading()).toBe('People');
    expect(items()).toEqual([
      'Kim Inventedkim@clinic.exampleStaffInvited, waiting for the personEmail: sent' +
        'Send again or cancel: Kim Invented',
      'Lee Inventedlee@clinic.exampleStaffJoinedChange or remove: Lee Invented',
      'Robin Inventedrobin@clinic.examplePractice Admin (you)JoinedChange or remove: Robin Invented',
    ]);
    page.unmount();

    const before = times(LIST);
    answers['GET session'] = as('STAFF');
    await open('/people');
    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'People' })).toBeNull();
    expect(times(LIST)).toBe(before);
  });

  it('can be asked for again when no answer came', async () => {
    answers[LIST] = unreachable;
    await open('/people');
    expect(reason()).toMatch(/^The people can't be shown/);
    answers[LIST] = team(you);
    await press('Try again');
    expect(items()).toHaveLength(1);
  });

  async function fillIn() {
    await open('/people');
    await press('Invite somebody');
    type('Name of the person', 'Sam Invented');
    type('Email address', 'sam@clinic.example');
    fireEvent.change(screen.getByLabelText('Role'), { target: { value: 'STAFF' } });
  }

  it('are invited with a role', async () => {
    await fillIn();
    answers[INVITE] = () => Response.json(kim);
    await press('Send the invitation');
    expect(bodyOf(INVITE)).toEqual({
      form: expect.any(String) as string,
      name: 'Sam Invented',
      email: 'sam@clinic.example',
      role: 'STAFF',
    });
    expect(status()).toBe('The invitation for sam@clinic.example is on its way.');
  });

  it('are not invited until every field is right, and all are named together', async () => {
    await open('/people');
    await press('Invite somebody');
    answers[INVITE] = wrongInvitation('NAME_MISSING', 'EMAIL_WRONG', 'ROLE_MISSING');
    await press('Send the invitation');
    expect(bodyOf(INVITE)).not.toHaveProperty('role');
    for (const label of ['Name of the person', 'Email address', 'Role']) {
      expect(screen.getByLabelText(label).getAttribute('aria-invalid')).toBe('true');
    }
    expect(document.activeElement).toBe(screen.getByLabelText('Name of the person'));

    answers[INVITE] = wrongInvitation('ROLE_MISSING');
    await press('Send the invitation');
    expect(document.activeElement).toBe(screen.getByLabelText('Role'));
  });

  it('are not invited with a taken address, and no practice is named', async () => {
    await fillIn();
    answers[INVITE] = problem(409, 'email-taken');
    await press('Send the invitation');
    expect(document.activeElement).toBe(screen.getByLabelText('Email address'));
    expect(screen.getByText(/Ask the person for a different address/).textContent).not.toMatch(
      /practice/i,
    );
    expect(valueOf('Name of the person')).toBe('Sam Invented');
    expect(valueOf('Role')).toBe('STAFF');
  });

  it('are invited once, also after a lost answer', async () => {
    await fillIn();
    answers[INVITE] = unreachable;
    await press('Send the invitation');
    expect(reason()).toMatch(/this form never invites anybody twice/);
    const first = bodyOf(INVITE);
    answers[INVITE] = () => Response.json(kim);
    await press('Send the invitation');
    expect(bodyOf(INVITE)).toEqual(first);
    expect(heading()).toBe('People');
  });

  it('get another link, or none any more', async () => {
    await open('/people');
    await press('Send again or cancel: Kim Invented');
    answers[SEND_AGAIN] = problem(409, 'email-taken');
    await press('Send again');
    expect(screen.getByText(/Ask the person for a different address/)).toBeTruthy();
    answers[SEND_AGAIN] = problem(403, 'practice-suspended');
    await press('Send again');
    expect(reason()).toMatch(/your practice is suspended/);
    answers[SEND_AGAIN] = () => Response.json(kim);
    await press('Send again');
    expect(bodyOf(SEND_AGAIN)).toEqual({ email: 'kim@clinic.example', timesSent: 1 });

    await press('Send again or cancel: Kim Invented');
    answers[CANCEL] = nothing;
    answers[LIST] = team(you);
    await press('Cancel this invitation');
    expect(status()).toBe('The invitation for Kim Invented is cancelled.');
    expect(items()).toHaveLength(1);
  });

  const limit = () =>
    Response.json(
      {
        type: 'about:blank',
        status: 429,
        code: 'invitation-limit',
        nextAt: '2027-01-15T03:29:01.25Z',
      },
      { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
    );

  it.each([
    ['too many were sent', limit, /^Nothing was sent.* at 2:30\spm on 15 January 2027\.$/],
    [
      'the server can do it only later',
      problem(503, 'temporarily-unavailable'),
      /^Nothing was sent this time\. Please try again in a moment\.$/,
    ],
    [
      'nobody knows whether it worked',
      problem(503, 'database-unavailable'),
      /may have been sent|see whether it worked/,
    ],
  ])('are told exactly what happened when %s', async (_, answer, words) => {
    answers['GET session'] = async () =>
      Response.json({
        ...((await as('PRACTICE_ADMIN')().json()) as object),
        timeZone: 'Australia/Sydney',
      });
    await fillIn();
    answers[INVITE] = answer;
    await press('Send the invitation');
    expect(reason()).toMatch(words);
    expect(valueOf('Email address')).toBe('sam@clinic.example');

    await press('Back to the people');
    await press('Send again or cancel: Kim Invented');
    expect(screen.getByText('If you send it again, it counts as sent by you.')).toBeTruthy();
    answers[SEND_AGAIN] = answer;
    await press('Send again');
    expect(reason()).toMatch(words);
  });

  it('are told that a suspended practice cancels nothing', async () => {
    await open('/people');
    await press('Send again or cancel: Kim Invented');
    answers[CANCEL] = problem(403, 'practice-suspended');
    await press('Cancel this invitation');
    expect(reason()).toBe('Nothing was changed, because your practice is suspended.');
  });

  it.each([
    ['STAFF', 'Make this person a Practice Admin', 'PRACTICE_ADMIN', 'is a Practice Admin now.'],
    ['PRACTICE_ADMIN', 'Change the role to Staff', 'STAFF', 'is Staff now.'],
  ])('get another role than %s', async (before, button, wanted, words) => {
    answers[LIST] = team({ ...lee, role: before }, you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    expect(heading()).toBe('Change a person');
    answers[ROLE] = unreachable;
    await press(button);
    expect(reason()).toMatch(/nothing is done twice/);
    answers[ROLE] = nothing;
    await press(button);
    expect(bodyOf(ROLE)).toEqual({ role: wanted });
    expect(status()).toBe(`Lee Invented ${words}`);
  });

  it('are removed only after a question', async () => {
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Remove from the practice');
    expect(heading()).toBe('Remove this person?');
    expect(times(REMOVE)).toBe(0);
    await press('Keep, and go back to the people');
    expect(items()).toHaveLength(3);
    expect(times(REMOVE)).toBe(0);

    await press('Change or remove: Lee Invented');
    await press('Remove from the practice');
    answers[REMOVE] = nothing;
    answers[LIST] = team(you);
    await press('Remove this person');
    expect(status()).toBe("Lee Invented doesn't belong to the practice any more.");
    expect(items()).toHaveLength(1);
  });

  it.each([
    ['last-practice-admin', 409, /always has two Practice Admins/],
    ['not-found', 404, /doesn't belong to the practice any more/],
    ['practice-suspended', 403, /your practice is suspended/],
  ])('stay as they were, with the reason %s', async (code, number, words) => {
    answers[ROLE] = problem(number, code);
    answers[REMOVE] = problem(number, code);
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Make this person a Practice Admin');
    expect(reason()).toMatch(words);
    await press('Remove from the practice');
    await press('Remove this person');
    expect(reason()).toMatch(words);
  });

  const leeReset = (state = 'RESET', emailState = 'NOT_SENT') => ({
    ...lee,
    state,
    emailState,
    timesSent: 1,
  });

  it('are reset only after a question, and once after a lost answer', async () => {
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Reset the sign-in');
    expect(heading()).toBe('Reset this sign-in?');
    expect(screen.getByText(/signed out on every computer at once/)).toBeTruthy();
    await press('Back to the people');
    expect(times(RESET)).toBe(0);

    await press('Change or remove: Lee Invented');
    await press('Reset the sign-in');
    answers[RESET] = unreachable;
    await press('Reset the sign-in');
    expect(reason()).toMatch(/nothing is done twice/);
    answers[RESET] = () => Response.json(leeReset());
    answers[LIST] = team(leeReset(), you);
    await press('Reset the sign-in');
    expect(asked.filter(({ what }) => what === RESET).map(({ body }) => body)).toEqual([
      { timesSent: 0, open: false },
      { timesSent: 0, open: false },
    ]);
    expect(status()).toBe(
      'The sign-in of Lee Invented is reset. The link for lee@clinic.example is on its way.',
    );
    expect(items()[0]).toContain('Sign-in reset, waiting for the personEmail: not sent yet');
  });

  it.each([
    ['RESET', 'RETURNED', /came back. The mailbox may be full/],
    ['RESET', 'FAILED', /could not be sent/],
    ['RESET', 'TRYING_AGAIN', /tried again by itself, but only as long as the link works\.$/],
    ['RESET_EXPIRED', 'DELIVERED', /The link doesn't work any more/],
    ['RESET_EXPIRED', 'DELAYED', /The link doesn't work any more/],
    ['RESET_EXPIRED', 'TRYING_AGAIN', /The link doesn't work any more/],
    ['RESET_EXPIRED', 'RETURNED', /came back. The mailbox may be full/],
    ['RESET_EXPIRED', 'FAILED', /could not be sent/],
    ['RESET', 'NOT_TRIED', /didn't try to deliver the email with the link\. Check/],
    ['RESET_EXPIRED', 'NOT_TRIED', /didn't try to .*, and the link doesn't work any more\. Check/],
  ])('get another link after a reset: %s, %s', async (state, emailState, words) => {
    answers[LIST] = team(leeReset(state, emailState), you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    expect(screen.getByText(words)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Remove from the practice' })).toBeTruthy();
    await press('Send another link to set up the sign-in');
    expect(heading()).toBe('Send another link?');
    expect(screen.getByText(words)).toBeTruthy();
    answers[RESET] = () => Response.json(leeReset());
    await press('Send another link');
    expect(bodyOf(RESET)).toEqual({ timesSent: 1, open: true });
    expect(heading()).toBe('People');
  });

  it('that finished meanwhile get no other link, and the page says so', async () => {
    answers[LIST] = team(leeReset(), you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Send another link to set up the sign-in');
    answers[RESET] = () => Response.json(lee);
    await press('Send another link');
    expect(status()).toBe(
      'Lee Invented has set up the sign-in again already, so nothing was sent.',
    );
  });

  const resetLimit = () =>
    Response.json(
      { type: 'about:blank', status: 429, code: 'reset-limit', nextAt: '2027-01-15T03:29:01.25Z' },
      { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
    );

  it.each<[string, Answer, RegExp]>([
    ['too many links', resetLimit, /^Nothing was sent.*too many links.*15 January 2027\.$/],
    [
      'another role',
      problem(403, 'not-allowed'),
      /is a Practice Admin or was one within the last 7 days/,
    ],
    ['another practice', problem(404, 'not-found'), /doesn't belong to the practice any more/],
    ['no way to the address', problem(409, 'address-hopeless'), /remove them and invite them/],
    ['suspended', problem(403, 'practice-suspended'), /your practice is suspended/],
    ['busy', problem(503, 'temporarily-unavailable'), /^Nothing was changed this time/],
    ['nobody knows', problem(503, 'database-unavailable'), /no answer came/],
  ])('are told why nobody was reset: %s', async (_, answer, words) => {
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Reset the sign-in');
    answers[RESET] = answer;
    await press('Reset the sign-in');
    expect(heading()).toBe('Reset this sign-in?');
    expect(reason()).toMatch(words);
  });

  it.each([
    ['RESET', 'NO_MAILBOX', /no such mailbox.*remove them and invite them with that one/],
    ['RESET', 'COMPLAINT', /marked as spam.*remove them and invite them with that one/],
    ['RESET_EXPIRED', 'NO_MAILBOX', /no such mailbox.*remove them and invite them with that one/],
    ['RESET_EXPIRED', 'COMPLAINT', /marked as spam.*remove them and invite them with that one/],
  ])('get no other link where none can arrive: %s, %s', async (state, emailState, words) => {
    answers[LIST] = team(leeReset(state, emailState), you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    expect(screen.getByText(words)).toBeTruthy();
    expect(screen.queryByText(/doesn't work any more/)).toBeNull();
    expect(screen.queryByRole('button', { name: /link/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Remove from the practice' })).toBeTruthy();
  });

  it.each([
    ['RESET', 'NOT_SENT', /^The sign-in of Lee Invented is reset\. The link .* is on its way\.$/],
    [
      'RESET',
      'DELIVERED',
      /^The sign-in .* was reset already, so nothing more was sent\. .*arrived/,
    ],
    ['RESET', 'NO_MAILBOX', /^The sign-in .* was reset already.*no such mailbox/],
    ['RESET_EXPIRED', 'SENT', /^The sign-in .* was reset already.*The link doesn't work any more/],
    ['RESET_EXPIRED', 'NOT_SENT', /^The sign-in .* was reset already.*The link doesn't work/],
  ])('are told only what the answer says: %s, %s', async (state, emailState, words) => {
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Reset the sign-in');
    answers[RESET] = () => Response.json(leeReset(state, emailState));
    await press('Reset the sign-in');
    expect(heading()).toBe('People');
    expect(status()).toMatch(words);
  });

  it('who were a Practice Admin a short time ago are reset by FilesAcross', async () => {
    answers[LIST] = team({ ...lee, resetNeedsCall: true }, you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    expect(screen.getByText(/was a Practice Admin within the last 7 days/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: /reset/i })).toBeNull();
  });

  it('become no Practice Admin while the sign-in is reset', async () => {
    answers[LIST] = team(leeReset(), you);
    const page = await open('/people');
    await press('Change or remove: Lee Invented');
    expect(screen.queryByRole('button', { name: 'Make this person a Practice Admin' })).toBeNull();
    expect(screen.getByText(/only after they have set up the sign-in again/)).toBeTruthy();
    page.unmount();

    // The page is older than the reset.
    answers[LIST] = team(lee, you);
    answers[ROLE] = problem(409, 'reset-open');
    await open('/people');
    await press('Change or remove: Lee Invented');
    await press('Make this person a Practice Admin');
    expect(reason()).toMatch(/because the sign-in of this person was reset/);
  });

  it('offer no reset of a Practice Admin, and none of oneself', async () => {
    answers[LIST] = team({ ...lee, role: 'PRACTICE_ADMIN', resetNeedsCall: true }, you);
    await open('/people');
    await press('Change or remove: Lee Invented');
    expect(screen.queryByRole('button', { name: /reset/i })).toBeNull();
    expect(screen.getByText(/FilesAcross can reset the sign-in after a call/)).toBeTruthy();
    await press('Back to the people');
    await press('Change or remove: Robin Invented');
    expect(screen.queryByText(/reset/i)).toBeNull();
  });

  it('end with the own role, or the own place in the practice', async () => {
    await open('/people');
    await press('Change or remove: Robin Invented');
    expect(screen.getByText('This is you.')).toBeTruthy();
    const OWN_ROLE = 'POST practices/1/team/people/robin/role';
    await press('Change the role to Staff');
    expect(heading()).toBe('Change your role to Staff?');
    expect(screen.getByText(/only another Practice Admin can undo it/)).toBeTruthy();
    expect(times(OWN_ROLE)).toBe(0);
    await press('Keep, and go back to the people');
    expect(items()).toHaveLength(3);
    expect(times(OWN_ROLE)).toBe(0);

    await press('Change or remove: Robin Invented');
    await press('Change the role to Staff');
    answers[OWN_ROLE] = problem(409, 'last-practice-admin');
    await press('Change my role to Staff');
    expect(reason()).toMatch(/always has two Practice Admins/);
    answers[OWN_ROLE] = () => {
      answers['GET session'] = as('STAFF');
      return nothing();
    };
    await press('Change my role to Staff');
    expect(bodyOf(OWN_ROLE)).toEqual({ role: 'STAFF' });
    await pass(0);
    expect(heading()).toBe('Home');
    cleanup();

    answers['GET session'] = as('PRACTICE_ADMIN');
    await open('/people');
    await press('Change or remove: Robin Invented');
    await press('Remove from the practice');
    expect(heading()).toBe('Remove yourself?');
    answers['DELETE practices/1/team/people/robin'] = () => {
      answers['GET session'] = signedOut;
      return nothing();
    };
    await press('Remove myself');
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  it.each([
    [LIST, []],
    [INVITE, ['Invite somebody', 'Send the invitation']],
    [SEND_AGAIN, ['Send again or cancel: Kim Invented', 'Send again']],
    [CANCEL, ['Send again or cancel: Kim Invented', 'Cancel this invitation']],
    [ROLE, ['Change or remove: Lee Invented', 'Make this person a Practice Admin']],
    [REMOVE, ['Change or remove: Lee Invented', 'Remove from the practice', 'Remove this person']],
    [RESET, ['Change or remove: Lee Invented', 'Reset the sign-in', 'Reset the sign-in']],
  ])('are hidden when the session ended before %s', async (what, buttons) => {
    answers[what] = () => {
      answers['GET session'] = signedOut;
      return signedOut();
    };
    await open('/people');
    for (const name of buttons) {
      await press(name);
    }
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  /** Its own practice is missing only when somebody else signed in in this browser. */
  it.each([
    [LIST, []],
    [INVITE, ['Invite somebody', 'Send the invitation']],
    [SEND_AGAIN, ['Send again or cancel: Kim Invented', 'Send again']],
    [CANCEL, ['Send again or cancel: Kim Invented', 'Cancel this invitation']],
  ])('are hidden when another practice signed in before %s', async (what, buttons) => {
    answers[what] = () => {
      answers['GET session'] = as('STAFF');
      return problem(404, 'not-found')();
    };
    await open('/people');
    for (const name of buttons) {
      await press(name);
    }
    await pass(0);
    expect(heading()).toBe('Home');
  });
});

const refused = problem(403, 'sign-in-refused');
const bodyOf = (what: string) => asked.findLast((one) => one.what === what)?.body;
const tick = (name: string) => {
  fireEvent.click(screen.getByRole('checkbox', { name }));
};
const RECOVERY_CODE = 'ABCD-EFGH-IJKL-MNOP-QRST-UVWX';

describe('signing in without the usual code', () => {
  async function fillIn() {
    await open('/');
    type('Email address', 'robin@clinic.example');
    type('Password', 'an invented password');
  }

  it('remembers this computer only with the tick', async () => {
    await fillIn();
    type('6-digit code', '123456');
    expect(screen.getByRole<HTMLInputElement>('checkbox').checked).toBe(false);
    tick('Remember this computer');
    answers['POST session'] = refused;
    await press('Sign in');

    expect(bodyOf('POST session')).toMatchObject({ code: '123456', remember: true });
  });

  it('asks for no code on a computer that is remembered', async () => {
    answers['GET remembered-computers'] = remembered(true);
    await fillIn();
    expect(screen.queryByLabelText('6-digit code')).toBeNull();
    answers['POST session'] = nothing;
    answers['GET session'] = signedIn;
    await press('Sign in');

    expect(heading()).toBe('Home');
    expect(bodyOf('POST session')).toEqual({
      email: 'robin@clinic.example',
      password: 'an invented password',
    });
  });

  it('asks for the code when the computer is not remembered any more', async () => {
    answers['GET remembered-computers'] = remembered(true);
    await fillIn();
    answers['POST session'] = refused;
    answers['GET remembered-computers'] = remembered(false);
    await press('Sign in');

    expect(reason()).toMatch(/If a code is asked now/);
    expect(screen.getByLabelText('6-digit code')).toBeTruthy();
    expect(valueOf('Password')).toBe('an invented password');
  });

  it('lets another person use a code on a computer that is remembered', async () => {
    answers['GET remembered-computers'] = remembered(true);
    await fillIn();
    type('Password', '');
    await press('Sign in');
    expect(reason()).toBe('Fill in your email address and your password.');
    await press('Use a code from my app');

    expect(screen.getByLabelText('6-digit code')).toBeTruthy();
    expect(reason()).toBe('');
  });

  it.each<[string, Answer]>([
    ['the server is unreachable', unreachable],
    ['the database is down', problem(503, 'database-unavailable')],
  ])('asks for the code when %s', async (_, answer) => {
    answers['GET remembered-computers'] = answer;
    await open('/');

    expect(screen.getByLabelText('6-digit code')).toBeTruthy();
  });

  it('keeps a code that was typed before the answer came', async () => {
    let decide: (answer: Response) => void = () => undefined;
    answers['GET remembered-computers'] = () =>
      new Promise<Response>((resolve) => {
        decide = resolve;
      });
    await open('/');
    type('6-digit code', '123');
    decide(remembered(true)());
    await pass(0);

    expect(valueOf('6-digit code')).toBe('123');
    type('6-digit code', '');
    expect(valueOf('6-digit code')).toBe('');
  });

  it('keeps the field for the code after a refusal, and offers the way back', async () => {
    answers['GET remembered-computers'] = remembered(true);
    await fillIn();
    await press('Use a code from my app');
    type('6-digit code', '123456');
    answers['POST session'] = refused;
    await press('Sign in');
    expect(valueOf('6-digit code')).toBe('');

    await press('Use only my password on this computer');
    expect(screen.queryByLabelText('6-digit code')).toBeNull();
    expect(reason()).toBe('');
    await press('Sign in');
    expect(bodyOf('POST session')).toEqual({
      email: 'robin@clinic.example',
      password: 'an invented password',
    });
  });

  it('offers only what works on a computer that is not remembered', async () => {
    await fillIn();
    await press('I lost my phone: use a recovery code');
    expect(screen.queryByText('Use only my password on this computer')).toBeNull();
  });

  it('stays with one way while a sign-in is being sent', async () => {
    answers['GET remembered-computers'] = remembered(true);
    await fillIn();
    answers['POST session'] = never;
    await press('Sign in');
    await press('Use a code from my app');
    await press('I lost my phone: use a recovery code');

    expect(screen.queryByLabelText('6-digit code')).toBeNull();
    expect(screen.queryByLabelText('Recovery code')).toBeNull();
  });

  it('asks for another recovery code when no answer came', async () => {
    await fillIn();
    await press('I lost my phone: use a recovery code');
    // As a program may copy it.
    type('Recovery code', `\u00a0${RECOVERY_CODE.replaceAll('-', '\u2011')}\u200b`);
    answers['POST session'] = unreachable;
    await press('Sign in');

    expect(times('POST session')).toBe(1);
    expect(reason()).toMatch(/recovery code may be used up/);
    expect(valueOf('Recovery code')).toBe('');
  });

  it('takes a recovery code instead', async () => {
    await fillIn();
    await press('I lost my phone: use a recovery code');
    type('Recovery code', 'ABCD-EFGH');
    await press('Sign in');
    expect(reason()).toMatch(/24 letters and digits/);
    expect(times('POST session')).toBe(0);

    type('Recovery code', RECOVERY_CODE.toLowerCase());
    answers['POST session'] = refused;
    await press('Sign in');
    expect(reason()).toMatch(/Each recovery code works only once/);
    expect(bodyOf('POST session')).toEqual({
      email: 'robin@clinic.example',
      password: 'an invented password',
      recoveryCode: RECOVERY_CODE.toLowerCase(),
    });

    answers['POST session'] = nothing;
    answers['GET session'] = session('NEW_APP');
    await press('Sign in');
    expect(heading()).toBe('Connect a new authenticator app');
    expect(screen.queryByText('Account security')).toBeNull();
  });
});

describe('connecting a new app', () => {
  const key = (letter: string) => () =>
    Response.json({ email: 'robin@clinic.example', key: letter.repeat(32) });

  beforeEach(async () => {
    answers['GET session'] = session('NEW_APP');
    await open('/security');
  });

  it('shows a key when asked, and goes on to the recovery codes', async () => {
    expect(times('POST new-app/open')).toBe(0);
    answers['POST new-app/open'] = key('A');
    screen.getByRole('button', { name: 'Show the key' }).focus();
    await press('Show the key');
    expect(screen.getByRole('img', { name: /^QR code/ })).toBeTruthy();
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
    type('6-digit code', '12');
    await press('Connect');
    expect(times('POST new-app/finish')).toBe(0);

    type('6-digit code', '123 456');
    answers['POST new-app/finish'] = problem(422, 'wrong-code');
    await press('Connect');
    expect(reason()).toMatch(/^This code is wrong/);
    expect(valueOf('6-digit code')).toBe('');

    type('6-digit code', '123 456');
    answers['POST new-app/finish'] = nothing;
    answers['GET session'] = session('SAVE_CODES');
    await press('Connect');
    expect(bodyOf('POST new-app/finish')).toEqual({ code: '123456' });
    expect(heading()).toBe('Save your recovery codes');
  });

  it('can make another key, and keeps the last one when that fails', async () => {
    answers['POST new-app/open'] = unreachable;
    await press('Show the key');
    expect(reason()).toMatch(/^There is a problem/);
    answers['POST new-app/open'] = key('A');
    await press('Show the key');
    answers['POST new-app/open'] = key('B');
    await press('Make another key');
    const shown = 'BBBB BBBB BBBB BBBB BBBB BBBB BBBB BBBB';
    expect(screen.getByText(shown)).toBeTruthy();

    type('6-digit code', '123456');
    answers['POST new-app/finish'] = unreachable;
    await press('Connect');
    expect(reason()).toMatch(/^There is a problem/);
    expect(screen.getByText(shown)).toBeTruthy();
    expect(valueOf('6-digit code')).toBe('123456');
  });

  it('shows a key no more that another window replaced', async () => {
    answers['POST new-app/open'] = key('A');
    await press('Show the key');
    type('6-digit code', '123456');
    answers['POST new-app/finish'] = problem(409, 'key-replaced');
    await press('Connect');

    expect(reason()).toMatch(/^A newer key was made in another window/);
    expect(screen.queryByRole('img', { name: /^QR code/ })).toBeNull();
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
    await press('Show the key');
    expect(valueOf('6-digit code')).toBe('');
    expect(reason()).toBe('');
  });

  it.each(['Show the key', 'Connect'])('sees at "%s" that the session ended', async (name) => {
    answers['POST new-app/open'] = key('A');
    if (name === 'Connect') {
      await press('Show the key');
      type('6-digit code', '123456');
    }
    answers['POST new-app/open'] = signedOut;
    answers['POST new-app/finish'] = signedOut;
    answers['GET session'] = signedOut;
    await press(name);

    expect(heading()).toBe('Sign in');
  });
});

describe('recovery codes', () => {
  const CODES = Array.from('ABCDEFGHIJ', (letter) =>
    RECOVERY_CODE.replace('ABCD', letter.repeat(4)),
  );
  const made = (set: string) => () =>
    Response.json({
      set,
      codes: CODES,
      email: 'robin@clinic.example',
      madeAt: '2026-12-24T01:00:00.123456Z',
    });
  const day = new Date('2026-12-24T01:00:00Z').toLocaleDateString('en-AU', { dateStyle: 'long' });
  const OWNER = `For robin@clinic.example, made on ${day}`;
  const shown = () => screen.queryAllByRole('listitem').map((item) => item.textContent);

  describe('at the end of a sign-in', () => {
    beforeEach(async () => {
      answers['GET session'] = session('SAVE_CODES');
      answers['POST recovery-codes/first'] = made('set-1');
      await open('/');
    });

    it('are made when asked, and the way on needs the tick', async () => {
      expect(times('POST recovery-codes/first')).toBe(0);
      expect(screen.queryByText('Account security')).toBeNull();
      screen.getByRole('button', { name: 'Show my codes' }).focus();
      await press('Show my codes');
      expect(shown()).toEqual(CODES);
      expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
      // During a sign-in the rest of an earlier set still works.
      expect(screen.queryByText(/^Your earlier codes don't work/)).toBeNull();
      await press('Continue');
      expect(reason()).toMatch(/^Save the codes first/);
      expect(times('POST recovery-codes/saved')).toBe(0);

      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = never;
      await press('Continue');
      await press('Saving…');
      expect(times('POST recovery-codes/saved')).toBe(1);
      expect(bodyOf('POST recovery-codes/saved')).toEqual({ set: 'set-1' });
    });

    it('are dated by the clock of the practice', async () => {
      const zone = { role: 'PRACTICE_ADMIN', practice: '1', timeZone: 'Australia/Sydney' };
      answers['GET session'] = () =>
        Response.json({
          ...zone,
          state: 'SAVE_CODES',
          ...MODE,
          endsInSeconds: 600,
          warnInSeconds: 0,
        });
      answers['POST recovery-codes/first'] = () =>
        Response.json({
          set: 'set-1',
          codes: CODES,
          email: 'robin@clinic.example',
          madeAt: '2026-12-24T13:30:00Z',
        });
      await pass(3000);
      await press('Show my codes');
      expect(screen.getByText('For robin@clinic.example, made on 25 December 2026')).toBeTruthy();
    });

    it('are gone from the screen once they are saved', async () => {
      await press('Show my codes');
      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = nothing;
      answers['GET session'] = signedIn;
      await press('Continue');

      expect(heading()).toBe('Home');
      expect(document.body.textContent).not.toContain(CODES[0]);
    });

    it('stay on the screen when no answer comes', async () => {
      await press('Show my codes');
      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = unreachable;
      await press('Continue');

      expect(reason()).toMatch(/^There is a problem/);
      expect(shown()).toEqual(CODES);
    });

    it('that another window replaced are shown no more', async () => {
      await press('Show my codes');
      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = problem(409, 'codes-replaced');
      await press('Continue');

      expect(reason()).toMatch(/^Newer codes were made/);
      expect(shown()).toEqual([]);
      expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
      expect(screen.getByRole('button', { name: 'Show my codes' })).toBeTruthy();
    });

    it('can be asked for again when no answer came', async () => {
      answers['POST recovery-codes/first'] = unreachable;
      await press('Show my codes');
      expect(reason()).toMatch(/^There is a problem/);
      answers['POST recovery-codes/first'] = made('set-2');
      await press('Show my codes');
      expect(shown()).toEqual(CODES);
    });

    it.each(['Show my codes', 'Continue'])('are not shown after the end: %s', async (name) => {
      if (name === 'Continue') {
        await press('Show my codes');
        tick('I have saved these codes');
      }
      answers['POST recovery-codes/first'] = problem(403, 'not-allowed');
      answers['POST recovery-codes/saved'] = signedOut;
      answers['GET session'] = signedOut;
      await press(name);

      expect(heading()).toBe('Sign in');
    });

    it('can be copied and printed', async () => {
      const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined);
      vi.stubGlobal('navigator', { clipboard: { writeText } });
      const print = vi.spyOn(window, 'print').mockImplementation(() => undefined);
      await press('Show my codes');
      await press('Copy all');
      expect(writeText).toHaveBeenCalledWith(
        ['FilesAcross recovery codes', OWNER, '', ...CODES].join('\n'),
      );
      expect(screen.getByText(/^The codes are copied/)).toBeTruthy();
      writeText.mockRejectedValue(new Error('not allowed'));
      await press('Copy all');
      expect(screen.getByText(/^The codes couldn't be copied/)).toBeTruthy();
      await press('Print');
      expect(print).toHaveBeenCalledOnce();
      expect(screen.getByText(OWNER).closest('.print\\:hidden')).toBeNull();
      print.mockRestore();
    });
  });

  describe('on the security page', () => {
    beforeEach(async () => {
      answers['GET session'] = signedIn;
      await open('/security');
    });

    async function ask(answer: Answer) {
      type('Password', 'an invented password');
      type('6-digit code', '123 456');
      answers['POST recovery-codes'] = answer;
      await press('Make new codes');
    }

    it('are made with the password and a code', async () => {
      expect(heading()).toBe('Account security');
      expect(screen.getByText(/The earlier ones stop working at once/)).toBeTruthy();
      await press('Make new codes');
      expect(reason()).toMatch(/^Fill in/);
      expect(times('POST recovery-codes')).toBe(0);

      await ask(made('set-1'));
      expect(bodyOf('POST recovery-codes')).toEqual({
        password: 'an invented password',
        code: '123456',
      });
      expect(shown()).toEqual(CODES);
      expect(screen.getByText(/^Your earlier codes don't work any more/)).toBeTruthy();
      expect(screen.getByText(OWNER)).toBeTruthy();
      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = nothing;
      await press('Continue');
      expect(heading()).toBe('Account security');
      expect(status()).toMatch(/^Your new codes are saved/);
      expect(shown()).toEqual([]);
    });

    it.each<[string, Answer, RegExp]>([
      ['refused', refused, /^The password or the code/],
      ['too many', problem(429, 'too-many-tries'), /^There were too many wrong tries/],
      ['no answer', unreachable, /^There is a problem. Your earlier codes may have stopped/],
    ])('say why not: %s', async (_, answer, words) => {
      await ask(answer);
      expect(reason()).toMatch(words);
      expect(valueOf('6-digit code')).toBe('');
      expect(valueOf('Password')).toBe('an invented password');
    });

    it('say when another window made newer ones', async () => {
      await ask(made('set-1'));
      tick('I have saved these codes');
      answers['POST recovery-codes/saved'] = problem(409, 'codes-replaced');
      await press('Continue');
      expect(status()).toMatch(/^Newer codes were made/);
    });

    it.each(['asking', 'saving'])('lead to the sign-in page after the end: %s', async (when) => {
      if (when === 'saving') {
        await ask(made('set-1'));
        tick('I have saved these codes');
      }
      answers['GET session'] = signedOut;
      answers['POST recovery-codes/saved'] = signedOut;
      await (when === 'saving' ? press('Continue') : ask(signedOut));
      expect(heading()).toBe('Sign in');
      expect(document.body.textContent).not.toContain(CODES[0]);
    });
  });
});

describe('forgetting all computers', () => {
  beforeEach(async () => {
    answers['GET session'] = signedIn;
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Account security' }));
    await pass(0);
  });

  it('says that it is done, and only then', async () => {
    answers['DELETE remembered-computers'] = unreachable;
    await press('Forget all my computers');
    expect(screen.getByText(/may still be remembered/)).toBeTruthy();
    answers['DELETE remembered-computers'] = nothing;
    await press('Forget all my computers');
    expect(screen.getByText(/^All computers are forgotten/)).toBeTruthy();
    expect(heading()).toBe('Account security');
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    expect(heading()).toBe('Home');
  });

  it('leads to the sign-in page after the end', async () => {
    answers['DELETE remembered-computers'] = signedOut;
    answers['GET session'] = signedOut;
    await press('Forget all my computers');
    expect(heading()).toBe('Sign in');
  });
});

describe('practices', () => {
  const ABN = '47 999 999 901';
  const practice = (name: string, switchedOn = ['TRANSFERS']) => ({
    id: `id of ${name}`,
    name,
    abn: '47999999901',
    check: 'NOT_CHECKED',
    checks: [],
    changedSinceCheck: false,
    switchedOn,
    createdAt: '2026-12-24T00:00:00Z',
  });
  const list =
    (...names: string[]) =>
    () =>
      Response.json({ practices: names.map((name) => practice(name)) });
  const inUse =
    (code: string, ...practices: string[]) =>
    () =>
      Response.json(
        {
          type: 'about:blank',
          status: 409,
          code,
          practices: practices.map((name) => ({ id: `id of ${name}`, name })),
        },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      );
  const created = (name: string) => () => Response.json(practice(name), { status: 201 });
  const sent = () =>
    asked
      .filter(({ what }) => what === 'POST practices')
      .map(
        ({ body }) => body as { form: string; name: string; abn: string; sharesAbnWith: string[] },
      );
  const described = (label: string) =>
    (screen.getByLabelText(label).getAttribute('aria-describedby') ?? '')
      .split(' ')
      .map((id) => document.getElementById(id)?.textContent)
      .join(' ');

  beforeEach(() => {
    answers['GET session'] = signedIn;
    answers['GET practices'] = list();
  });
  async function fillIn(name = 'Invented Clinic', abn = ABN) {
    await open('/practices');
    await press('Add a practice');
    type('Name of the practice', name);
    type('ABN', abn);
  }

  it('are one step from the home page', async () => {
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Practices' }));
    await pass(0);

    expect(heading()).toBe('Practices');
    expect(screen.getByText('There are no practices yet.')).toBeTruthy();
  });

  it('are listed with their ABN, their check and what is switched on', async () => {
    answers['GET practices'] = () =>
      Response.json({ practices: [practice('First Clinic'), practice('Second Clinic', [])] });
    await open('/practices');

    const [first, second] = screen.getAllByRole('listitem').map((item) => item.textContent);
    expect(first).toBe(
      `First ClinicABN ${ABN}Not checked yetRecord transfers: onChecks of First ClinicPeople of First ClinicSuspend or stop First ClinicPublic page of First ClinicAct in this clinic: First Clinic`,
    );
    expect(second).toBe(
      `Second ClinicABN ${ABN}Not checked yetRecord transfers: offChecks of Second ClinicPeople of Second ClinicSuspend or stop Second ClinicPublic page of Second ClinicAct in this clinic: Second Clinic`,
    );
  });

  it('say what is to be checked, and who checked what and when', async () => {
    const recorded = (...kinds: string[]) =>
      kinds.map((kind) => ({ kind, by: 'Robin Invented', at: '2026-12-24T04:05:00Z' }));
    answers['GET practices'] = () =>
      Response.json({
        practices: [
          { ...practice('Ready'), check: 'READY' },
          { ...practice('Partly'), check: 'READY', checks: recorded('ABN') },
          { ...practice('Done'), check: 'CHECKED', checks: recorded('ABN', 'LISTING', 'CALL') },
          { ...practice('Changed'), check: 'READY', changedSinceCheck: true, emailState: 'SENT' },
          { ...practice('Unread'), check: 'READY', changedSinceCheck: true, emailState: 'FAILED' },
        ],
      });
    await open('/practices');

    const [ready, partly, done, changed, unread] = screen
      .getAllByRole('listitem')
      .map((item) => item.textContent);
    expect(ready).toContain('Ready to checkRecord');
    expect(partly).toMatch(
      /Ready to check1 of 3 checks is recorded\.ABN: Robin Invented, 2\d December 2026, /,
    );
    expect(done).toMatch(/CheckedABN: Robin .*Public listing: Robin .*Phone call: Robin /);
    expect(changed).toContain("so it can't send until you check it again.");
    expect(done).not.toContain('again');
    // Whoever only looks at the list also sees that the email about it failed.
    expect(unread).toContain('There is a problem with the email that tells you about it.');
    expect(unread).toContain('could not be sent');
    expect(changed).not.toContain('email');
  });

  it.each(['PRACTICE_ADMIN', 'STAFF'])('are not offered to the role %s', async (role) => {
    answers['GET session'] = () =>
      Response.json({
        role,
        state: 'SIGNED_IN',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    await open('/practices');

    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'Practices' })).toBeNull();
    expect(times('GET practices')).toBe(0);
  });

  it('can be asked for again when no answer came', async () => {
    answers['GET practices'] = unreachable;
    await open('/practices');
    expect(reason()).toMatch(/^The practices can't be shown/);
    expect(screen.queryByText('There are no practices yet.')).toBeNull();

    answers['GET practices'] = list('Invented Clinic');
    await press('Try again');
    expect(screen.getByText('Invented Clinic')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('are not shown after the end of the session', async () => {
    await open('/');
    answers['GET practices'] = signedOut;
    answers['GET session'] = signedOut;
    fireEvent.click(screen.getByRole('link', { name: 'Practices' }));
    await pass(0);

    expect(heading()).toBe('Sign in');
  });

  it('are added with a name and an ABN', async () => {
    await fillIn();
    expect(heading()).toBe('Add a practice');
    answers['POST practices'] = created('Invented Clinic');
    answers['GET practices'] = list('Invented Clinic');
    await press('Add');

    expect(sent()).toEqual([
      { form: expect.any(String) as string, name: 'Invented Clinic', abn: ABN, sharesAbnWith: [] },
    ]);
    expect(heading()).toBe('Practices');
    expect(document.activeElement?.textContent).toBe('Practices');
    expect(status()).toBe('Invented Clinic was added.');
    expect(screen.getByRole('listitem').textContent).toContain('Invented Clinic');
  });

  it.each([
    ['name-missing', 'Name of the practice', /Fill in the name/],
    ['name-too-long', 'Name of the practice', /too long/],
    ['abn-not-11-digits', 'ABN', /An ABN has 11 digits/],
    ['abn-wrong', 'ABN', /check digits/],
  ])('say beside the field why it was not accepted: %s', async (code, label, words) => {
    await fillIn();
    answers['POST practices'] = problem(422, code);
    await press('Add');

    const field = screen.getByLabelText(label);
    expect(described(label)).toMatch(words);
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(field);
    expect(valueOf('Name of the practice')).toBe('Invented Clinic');
    const other = label === 'ABN' ? 'Name of the practice' : 'ABN';
    expect(screen.getByLabelText(other).getAttribute('aria-invalid')).toBe('false');
  });

  it('name who has the same ABN, and are added with a second press', async () => {
    await fillIn();
    answers['POST practices'] = inUse('abn-in-use', 'First Clinic', 'Second Clinic');
    await press('Add');
    expect(reason()).toMatch(/already have the same ABN: First Clinic and Second Clinic\./);
    expect(document.activeElement).toBe(screen.getByRole('alert'));

    answers['POST practices'] = created('Invented Clinic');
    await press('Add it with the same ABN');
    expect(sent().map(({ sharesAbnWith }) => sharesAbnWith)).toEqual([
      [],
      ['id of First Clinic', 'id of Second Clinic'],
    ]);
    expect(heading()).toBe('Practices');
  });

  it('warn again when another practice with this ABN came in between', async () => {
    await fillIn();
    answers['POST practices'] = inUse('abn-in-use', 'First Clinic');
    await press('Add');
    answers['POST practices'] = inUse('abn-in-use', 'First Clinic', 'Second Clinic');
    await press('Add it with the same ABN');
    expect(heading()).toBe('Add a practice');
    expect(reason()).toMatch(/already have the same ABN: First Clinic and Second Clinic\./);
    expect(document.activeElement).toBe(screen.getByRole('alert'));

    await press('Add it with the same ABN');
    expect(sent().map(({ sharesAbnWith }) => sharesAbnWith)).toEqual([
      [],
      ['id of First Clinic'],
      ['id of First Clinic', 'id of Second Clinic'],
    ]);
  });

  it('ask again when the ABN was changed after the warning', async () => {
    await fillIn();
    answers['POST practices'] = inUse('abn-in-use', 'First Clinic');
    await press('Add');
    expect(reason()).toMatch(/^This practice already has the same ABN: First Clinic\./);
    type('ABN', '28 999 999 902');
    expect(reason()).toBe('');
    await press('Add');

    expect(sent().map(({ sharesAbnWith }) => sharesAbnWith)).toEqual([[], []]);
  });

  it('are sent once at a time, and the form waits for the answer', async () => {
    await fillIn();
    answers['POST practices'] = never;
    await press('Add');
    await press('Adding…');
    await press('Back to the list');

    expect(sent()).toHaveLength(1);
    expect(heading()).toBe('Add a practice');
  });

  it('keep the same form after a lost answer, so nothing is added twice', async () => {
    await fillIn();
    answers['POST practices'] = unreachable;
    await press('Add');
    expect(reason()).toMatch(/may have been added/);
    answers['POST practices'] = created('Invented Clinic');
    await press('Add');
    const [first, again] = sent();
    expect(again).toEqual(first);

    await press('Add a practice');
    type('Name of the practice', 'Other Clinic');
    type('ABN', ABN);
    await press('Add');
    expect(sent()[2]?.form).not.toBe(first?.form);
  });

  it('say when an earlier try had worked with other details', async () => {
    await fillIn('New Name');
    answers['POST practices'] = inUse('form-used', 'Old Name');
    await press('Add');

    expect(heading()).toBe('Practices');
    expect(status()).toMatch(/^An earlier try had worked: Old Name was added then/);
  });

  it('are not added after the end of the session', async () => {
    await fillIn();
    answers['POST practices'] = signedOut;
    answers['GET session'] = signedOut;
    await press('Add');

    expect(heading()).toBe('Sign in');
  });

  it('can be left without adding one', async () => {
    await fillIn();
    await press('Back to the list');

    expect(heading()).toBe('Practices');
    expect(status()).toBe('');
    expect(sent()).toHaveLength(0);
  });
});

describe('the checks of a practice', () => {
  const SEE = 'GET practices/1/checks';
  const RECORD_ABN = 'POST practices/1/checks/abn';
  const RECORD_LISTING = 'POST practices/1/checks/listing';
  const RECORD_CALL = 'POST practices/1/checks/call';
  const READY = {
    version: 4,
    check: 'READY',
    details: {
      name: 'Invented Clinic',
      abn: '47999999901',
      phone: '0255501234',
      replyInbox: 'replies@clinic.example',
    },
    nameMixesAlphabets: false,
    missing: [],
    checks: [],
    practiceAdmins: [
      { id: 'kim', name: 'Kim Invented', email: 'kim@clinic.example' },
      { id: 'sam', email: 'sam@clinic.example' },
    ],
  };
  const recorded = (kind: string, found: object, timesRecorded = 1) => ({
    kind,
    by: 'Robin Invented',
    at: '2026-12-24T04:05:00Z',
    timesRecorded,
    ...found,
  });
  const ABN_CHECK = recorded('ABN', { registerName: 'Invented Pty Ltd' });
  const LISTING_CHECK = recorded('LISTING', { listing: 'https://listing.example/a' });
  const KIM = { id: 'kim', name: 'Kim Invented', email: 'kim@clinic.example' };
  const CALL_CHECK = recorded('CALL', { practiceAdmin: KIM });
  const page =
    (more: object = {}) =>
    () =>
      Response.json({ ...READY, ...more });
  const wrong =
    (...what: string[]) =>
    () =>
      Response.json(
        { type: 'about:blank', status: 422, code: 'check-wrong', wrong: what },
        { status: 422, headers: { 'Content-Type': 'application/problem+json' } },
      );
  const lastBody = (what: string) => asked.findLast((one) => one.what === what)?.body;
  const text = () => screen.getByRole('main').textContent;
  const tick = (label: string) => {
    fireEvent.click(screen.getByLabelText(label));
  };
  const isTicked = (label: string) => screen.getByLabelText<HTMLInputElement>(label).checked;
  const REGISTER = 'Name in the register';
  const ABN_TICK = 'The ABN is active and belongs to Invented Clinic';
  const LISTING_TICK = 'The page shows Invented Clinic with the number (02) 5550 1234';
  const PERSON_TICK = 'The practice confirmed that this person is its Practice Admin';
  const INBOX_TICK = 'The practice confirmed replies@clinic.example as its Reply Inbox';

  beforeEach(() => {
    answers['GET session'] = signedIn;
    answers[SEE] = page();
  });

  it('are one step from the list', async () => {
    answers['GET practices'] = () =>
      Response.json({
        practices: [
          {
            id: '1',
            name: 'Invented Clinic',
            abn: '47999999901',
            check: 'READY',
            checks: [],
            changedSinceCheck: false,
            switchedOn: [],
          },
        ],
      });
    await open('/practices');
    fireEvent.click(screen.getByRole('link', { name: 'Checks of Invented Clinic' }));
    await pass(0);

    expect(heading()).toBe('Checks of a practice');
    for (const shown of [
      'Ready to check',
      '47 999 999 901',
      '(02) 5550 1234',
      'replies@clinic.example',
    ]) {
      expect(text()).toContain(shown);
    }
  });

  it.each(['PRACTICE_ADMIN', 'STAFF'])('are not there for the role %s', async (role) => {
    answers['GET session'] = () =>
      Response.json({
        role,
        state: 'SIGNED_IN',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    await open('/checks/1');
    expect(heading()).toBe('Home');
    expect(times(SEE)).toBe(0);
  });

  it('can be asked for again when no answer came', async () => {
    answers[SEE] = unreachable;
    await open('/checks/1');
    expect(reason()).toMatch(/^The checks can't be shown/);
    answers[SEE] = page();
    await press('Try again');
    expect(text()).toContain('Ready to check');
  });

  it('are not there for an unknown practice', async () => {
    answers[SEE] = problem(404, 'not-found');
    await open('/checks/1');
    expect(reason()).toBe('There is no such practice.');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('wait until the practice has filled in everything', async () => {
    answers[SEE] = page({
      check: 'NOT_CHECKED',
      details: { name: 'Invented Clinic', abn: '47999999901' },
      missing: ['PHONE', 'REPLY_INBOX'],
    });
    await open('/checks/1');
    expect(text()).toContain('must fill in its listed phone number and Reply Inbox.');
    expect(screen.queryByRole('button', { name: 'Record the call' })).toBeNull();
  });

  it('are recorded one after another, for the details on the page', async () => {
    await open('/checks/1');
    type(REGISTER, 'Invented Pty Ltd');
    tick(ABN_TICK);
    answers[RECORD_ABN] = page({ checks: [ABN_CHECK] });
    await press('Record the ABN check');
    expect(lastBody(RECORD_ABN)).toEqual({
      version: 4,
      timesRecorded: 0,
      registerName: 'Invented Pty Ltd',
      confirmed: true,
    });
    expect(document.activeElement?.textContent).toBe('This check is recorded.');
    expect(text()).toMatch(/Checked by Robin Invented on 2\d December 2026, /);
    expect(text()).toContain('Name in the register: Invented Pty Ltd');

    type('Address of the page', 'https://listing.example/a');
    tick(LISTING_TICK);
    answers[RECORD_LISTING] = page({ checks: [ABN_CHECK, LISTING_CHECK] });
    await press('Record the listing check');
    expect(lastBody(RECORD_LISTING)).toEqual({
      version: 4,
      timesRecorded: 0,
      address: 'https://listing.example/a',
      confirmed: true,
    });

    type('Number that you called', '02 5550 1234');
    type('Practice Admin whom they confirmed', 'kim');
    tick(PERSON_TICK);
    tick(INBOX_TICK);
    answers[RECORD_CALL] = page({
      check: 'CHECKED',
      checks: [ABN_CHECK, LISTING_CHECK, CALL_CHECK],
    });
    await press('Record the call');
    expect(lastBody(RECORD_CALL)).toEqual({
      version: 4,
      timesRecorded: 0,
      numberCalled: '02 5550 1234',
      practiceAdmin: 'kim',
      practiceAdminConfirmed: true,
      replyInboxConfirmed: true,
    });
    expect(document.activeElement?.textContent).toMatch(/so the practice is checked now\.$/);
    expect(text()).toContain('Confirmed: Kim Invented, kim@clinic.example as the Practice Admin');
  });

  it('show the listing only as a link, and only to the web', async () => {
    answers[SEE] = page({ checks: [LISTING_CHECK] });
    const first = await open('/checks/1');
    const link = screen.getByRole('link', { name: /^Open the listing in a new tab/ });
    expect(link.getAttribute('href')).toBe('https://listing.example/a');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    first.unmount();

    answers[SEE] = page({ checks: [recorded('LISTING', { listing: 'javascript:alert(1)' })] });
    await open('/checks/1');
    expect(screen.queryByRole('link', { name: /^Open the listing/ })).toBeNull();
  });

  /** OTHER_NUMBER. */
  it('say everything that must be corrected at once, and go to the first', async () => {
    await open('/checks/1');
    type('Number that you called', '02 5550 5678');
    answers[RECORD_CALL] = wrong('NUMBER_DIFFERENT', 'PRACTICE_ADMIN_MISSING');
    await press('Record the call');

    expect(document.activeElement).toBe(screen.getByLabelText('Number that you called'));
    expect(text()).toContain('This is not the listed phone number of the practice');
    expect(text()).toContain('Choose the person whom the practice confirmed.');
    expect(valueOf('Number that you called')).toBe('02 5550 5678');
  });

  it('go to a missing tick, and to a missing person', async () => {
    await open('/checks/1');
    answers[RECORD_ABN] = wrong('ABN_NOT_CONFIRMED');
    await press('Record the ABN check');
    expect(document.activeElement).toBe(screen.getByLabelText(ABN_TICK));
    answers[RECORD_CALL] = wrong('PRACTICE_ADMIN_MISSING');
    await press('Record the call');
    expect(document.activeElement).toBe(
      screen.getByLabelText('Practice Admin whom they confirmed'),
    );
  });

  /** CHANGED_MEANWHILE. */
  it('show new details, keep what was typed, and need every tick again', async () => {
    await open('/checks/1');
    type(REGISTER, 'Invented Pty Ltd');
    tick(ABN_TICK);
    tick(INBOX_TICK);
    answers[RECORD_ABN] = problem(409, 'details-changed');
    answers[SEE] = page({ version: 5, details: { ...READY.details, phone: '0255505678' } });
    await press('Record the ABN check');

    expect(reason()).toMatch(/^Nothing was recorded, because the practice changed its details/);
    expect(reason()).toContain('Everything is shown as it is now.');
    expect(text()).toContain('(02) 5550 5678');
    expect(valueOf(REGISTER)).toBe('Invented Pty Ltd');
    expect(isTicked(ABN_TICK)).toBe(false);
    expect(isTicked(INBOX_TICK)).toBe(false);

    answers[RECORD_ABN] = wrong('ABN_NOT_CONFIRMED');
    await press('Record the ABN check');
    expect(lastBody(RECORD_ABN)).toMatchObject({ version: 5, confirmed: false });
  });

  it('say so when the new details could not be shown', async () => {
    await open('/checks/1');
    answers[RECORD_ABN] = problem(409, 'details-changed');
    answers[SEE] = unreachable;
    await press('Record the ABN check');
    expect(reason()).toContain('The page still shows what was there before');
  });

  it('can be corrected, unless another window was first', async () => {
    answers[SEE] = page({ check: 'CHECKED', checks: [ABN_CHECK, LISTING_CHECK, CALL_CHECK] });
    await open('/checks/1');
    expect(screen.queryByLabelText(REGISTER)).toBeNull();
    await press('Correct the ABN check');
    expect(valueOf(REGISTER)).toBe('Invented Pty Ltd');
    expect(isTicked(ABN_TICK)).toBe(false);
    type(REGISTER, 'Corrected Pty Ltd');
    answers[RECORD_ABN] = problem(409, 'check-changed');
    answers[SEE] = page({
      check: 'CHECKED',
      checks: [recorded('ABN', { registerName: 'Theirs' }, 2), LISTING_CHECK, CALL_CHECK],
    });
    await press('Record the ABN check');
    expect(lastBody(RECORD_ABN)).toMatchObject({ timesRecorded: 1 });
    expect(reason()).toContain('recorded in another window or by somebody else');
    expect(text()).toContain('Name in the register: Theirs');
    expect(valueOf(REGISTER)).toBe('Corrected Pty Ltd');

    await press('Close the ABN check without changing it');
    expect(screen.queryByLabelText(REGISTER)).toBeNull();
  });

  it('keep every other form open, with what was typed', async () => {
    answers[SEE] = page({ checks: [ABN_CHECK, LISTING_CHECK] });
    await open('/checks/1');
    await press('Correct the ABN check');
    await press('Correct the listing check');
    type(REGISTER, 'Corrected Pty Ltd');
    tick(ABN_TICK);
    tick(LISTING_TICK);
    type('Number that you called', '02 5550');
    const listing = recorded('LISTING', { listing: 'https://listing.example/b' }, 2);
    answers[RECORD_LISTING] = page({ checks: [ABN_CHECK, listing] });
    await press('Record the listing check');

    expect(screen.queryByLabelText('Address of the page')).toBeNull();
    expect(valueOf(REGISTER)).toBe('Corrected Pty Ltd');
    expect(isTicked(ABN_TICK)).toBe(true);
    expect(valueOf('Number that you called')).toBe('02 5550');
  });

  /** A second press must not overwrite what nobody has looked at. */
  it('keep what was typed, without its ticks, when another window recorded it first', async () => {
    await open('/checks/1');
    type(REGISTER, 'Mine Pty Ltd');
    tick(ABN_TICK);
    tick(LISTING_TICK);
    answers[RECORD_ABN] = problem(409, 'check-changed');
    answers[SEE] = page({ checks: [recorded('ABN', { registerName: 'Theirs' })] });
    await press('Record the ABN check');

    expect(text()).toContain('Name in the register: Theirs');
    expect(valueOf(REGISTER)).toBe('Mine Pty Ltd');
    expect(isTicked(ABN_TICK)).toBe(false);
    expect(isTicked(LISTING_TICK)).toBe(true);

    answers[RECORD_ABN] = wrong('ABN_NOT_CONFIRMED');
    await press('Record the ABN check');
    expect(lastBody(RECORD_ABN)).toMatchObject({ timesRecorded: 1, confirmed: false });
  });

  it('keep the form of a check that somebody else recorded meanwhile', async () => {
    await open('/checks/1');
    type(REGISTER, 'Mine Pty Ltd');
    tick(ABN_TICK);
    answers[RECORD_LISTING] = page({
      checks: [recorded('ABN', { registerName: 'Theirs' }), LISTING_CHECK],
    });
    await press('Record the listing check');

    expect(text()).toContain('Name in the register: Theirs');
    expect(valueOf(REGISTER)).toBe('Mine Pty Ltd');
    expect(isTicked(ABN_TICK)).toBe(false);
  });

  it('need a new tick for another person, and only that one', async () => {
    await open('/checks/1');
    type('Practice Admin whom they confirmed', 'kim');
    tick(PERSON_TICK);
    tick(INBOX_TICK);
    type('Practice Admin whom they confirmed', 'sam');
    expect(isTicked(PERSON_TICK)).toBe(false);
    expect(isTicked(INBOX_TICK)).toBe(true);
  });

  it('say so when something is missing by now, and show the page as it is', async () => {
    await open('/checks/1');
    answers[RECORD_ABN] = problem(409, 'practice-not-ready');
    answers[SEE] = page({ check: 'NOT_CHECKED', missing: ['SOFTWARE'] });
    await press('Record the ABN check');

    expect(reason()).toMatch(/^Nothing was recorded, because something is missing in the details/);
    expect(reason()).toContain('Everything is shown as it is now.');
    expect(text()).toContain('Before you can check it, the practice must fill in its practice');
    expect(screen.queryByRole('button', { name: 'Record the ABN check' })).toBeNull();
  });

  it('can be corrected when something else is missing by now', async () => {
    const missing = ['SOFTWARE', 'COLOUR'];
    answers[SEE] = page({
      check: 'CHECKED',
      missing,
      checks: [ABN_CHECK, LISTING_CHECK, CALL_CHECK],
    });
    const first = await open('/checks/1');
    expect(text()).not.toContain('Before you can');
    await press('Correct the ABN check');
    expect(valueOf(REGISTER)).toBe('Invented Pty Ltd');
    first.unmount();

    answers[SEE] = page({ check: 'NOT_CHECKED', missing, checks: [ABN_CHECK] });
    await open('/checks/1');
    expect(text()).toContain('Before you can record another check, the practice must fill in');
    expect(text()).not.toContain('Before you can check it');
    expect(screen.queryByRole('button', { name: 'Record the call' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Correct the ABN check' })).toBeTruthy();
  });

  it('still name a confirmed person who is no Practice Admin any more', async () => {
    const practiceAdmin = { id: 'lee', name: 'Lee Before', email: 'lee@clinic.example' };
    answers[SEE] = page({ checks: [recorded('CALL', { practiceAdmin })] });
    await open('/checks/1');
    expect(text()).toContain('Confirmed: Lee Before, lee@clinic.example as the Practice Admin');
    await press('Correct the call');
    expect(valueOf('Practice Admin whom they confirmed')).toBe('');
  });

  it('warn about a name that mixes alphabets', async () => {
    const first = await open('/checks/1');
    expect(text()).not.toContain('alphabets');
    first.unmount();
    answers[SEE] = page({ nameMixesAlphabets: true });
    await open('/checks/1');
    expect(text()).toContain('The name mixes letters of different alphabets.');
  });

  it('are sent one at a time, and once', async () => {
    await open('/checks/1');
    answers[RECORD_ABN] = never;
    await press('Record the ABN check');
    for (const button of screen.getAllByRole('button', { name: 'Recording…' })) {
      fireEvent.click(button);
    }
    await pass(0);
    expect(asked.filter(({ what }) => what.startsWith('POST'))).toHaveLength(1);
  });

  it('say that it may have worked when no answer came', async () => {
    await open('/checks/1');
    type(REGISTER, 'Invented Pty Ltd');
    answers[RECORD_ABN] = unreachable;
    await press('Record the ABN check');
    expect(reason()).toMatch(/it may have worked although no answer came/);
    expect(valueOf(REGISTER)).toBe('Invented Pty Ltd');
  });

  it('end on the sign-in page when the session has ended', async () => {
    await open('/checks/1');
    answers['GET session'] = signedOut;
    answers[RECORD_ABN] = signedOut;
    await press('Record the ABN check');
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  /** CHANGED_LATER and CHANGED_BACK. */
  it('show what changed since the last check, and when its email failed', async () => {
    const lastChecked = {
      details: { ...READY.details, phone: '0255509999' },
      checkedAt: '2026-12-20T04:05:00Z',
      changed: ['PHONE'],
      emailState: 'FAILED',
    };
    answers[SEE] = page({ lastChecked });
    const first = await open('/checks/1');
    expect(text()).toContain('was checked on 20 December 2026, and its details changed since');
    expect(text()).toContain('(02) 5550 1234Checked before: (02) 5550 9999');
    expect(text()).toContain('Email: could not be sent.');
    first.unmount();

    answers[SEE] = page({
      lastChecked: { ...lastChecked, details: READY.details, changed: [], emailState: 'SENT' },
    });
    await open('/checks/1');
    expect(text()).toContain('They are the same again now');
    expect(text()).not.toContain('Checked before');
    expect(text()).not.toContain('Email:');
  });

  /** CHANGED_LATER, for the practice itself. */
  it('tell the practice why it can not send any more', async () => {
    const stopped = { version: 3, checked: false, stopped: true, changed: ['NAME', 'PHONE'] };
    answers['GET session'] = () =>
      Response.json({
        role: 'PRACTICE_ADMIN',
        state: 'SIGNED_IN',
        practice: '1',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    const own = (check: object) => () => Response.json({ name: 'Invented Clinic', check });
    const details = (check: object) => () =>
      Response.json({
        abn: '47999999901',
        version: 5,
        name: 'Invented Clinic',
        missing: [],
        check,
      });
    answers['GET practices/1'] = own(stopped);
    answers['GET practices/1/details'] = details(stopped);
    answers['GET practices/1/public-page'] = () => Response.json(NO_PUBLIC_PAGE);
    const home = await open('/');
    expect(text()).toContain("Your practice can't send at the moment.");
    expect(text()).toContain('the name and the listed phone number changed since');
    expect(text()).not.toContain('We were told');
    home.unmount();
    const settings = await open('/practice');
    expect(text()).toContain("Your practice can't send at the moment.");
    settings.unmount();

    answers['GET practices/1'] = own({ ...stopped, changed: [] });
    const back = await open('/');
    expect(text()).toContain('They are the same again now');
    back.unmount();

    // While it is checked, the page says what a change would do, and then what it did.
    answers['GET practices/1/details'] = details({ ...stopped, checked: true, stopped: false });
    await open('/practice');
    expect(text()).toContain('We have checked your practice.');
    answers['POST practices/1/details'] = details({ ...stopped, version: 4 });
    await press('Save the details');
    expect(text()).not.toContain('We have checked your practice.');
    expect(text()).toContain("Your practice can't send at the moment.");

    // Checked again meanwhile, which gives no new version.
    answers['POST practices/1/details'] = details({
      ...stopped,
      version: 4,
      checked: true,
      stopped: false,
    });
    await press('Save the details');
    expect(text()).toContain('We have checked your practice.');
    expect(text()).not.toContain("Your practice can't send at the moment.");
  });
});

describe('the settings of a practice', () => {
  const SEE = 'GET practices/1/details';
  const SAVE = 'POST practices/1/details';
  const INBOX = 'POST practices/1/reply-inbox';
  const ANOTHER = 'POST practices/1/reply-inbox/another-code';
  const CONFIRM = 'POST practices/1/reply-inbox/confirm';
  const WITHDRAW = 'POST practices/1/reply-inbox/withdraw';
  const EMPTY = {
    abn: '47999999901',
    version: 1,
    name: 'Invented Clinic',
    missing: ['PHONE', 'REPLY_INBOX', 'SOFTWARE', 'STATE', 'TIME_ZONE', 'COLOUR'],
    check: NOT_CHECKED,
  };
  const FULL = {
    ...EMPTY,
    version: 5,
    phone: '0255501234',
    software: 'Invented Software',
    colour: OUR_COLOUR,
    state: 'NSW',
    timeZone: 'Australia/Sydney',
    missing: ['REPLY_INBOX'],
  };
  const WAITING = {
    ...FULL,
    newReplyInbox: {
      id: 'inbox-1',
      address: 'replies@clinic.example',
      codesSent: 1,
      codeState: 'WORKS',
      codeWorksUntil: '2027-01-15T02:05:00Z',
      emailState: 'NOT_SENT',
    },
  };
  const CONFIRMED = {
    ...FULL,
    replyInbox: { id: 'inbox-1', address: 'replies@clinic.example' },
    missing: [],
  };
  const details =
    (now: object, more: object = {}) =>
    () =>
      Response.json({ ...now, ...more });
  const admin =
    (timeZone?: string, role = 'PRACTICE_ADMIN', endsInSeconds = 28_800) =>
    () =>
      Response.json({
        role,
        state: 'SIGNED_IN',
        practice: '1',
        timeZone,
        ...MODE,
        endsInSeconds,
        warnInSeconds: Math.max(0, endsInSeconds - 600),
      });
  const wrong =
    (...what: string[]) =>
    () =>
      Response.json(
        { type: 'about:blank', status: 422, code: 'details-wrong', wrong: what },
        { status: 422, headers: { 'Content-Type': 'application/problem+json' } },
      );
  /** An answer that the test gives when it wants. */
  function later(what: string) {
    let give: (response: Response) => void = () => undefined;
    answers[what] = () =>
      new Promise((resolve) => {
        give = resolve;
      });
    return async (answer: () => Response) => {
      give(answer());
      await pass(0);
    };
  }
  const lastBody = (what: string) => asked.findLast((one) => one.what === what)?.body;
  const described = (label: string) =>
    (screen.getByLabelText(label).getAttribute('aria-describedby') ?? '')
      .split(' ')
      .map((id) => document.getElementById(id)?.textContent)
      .join(' ');
  const checklist = () => screen.getAllByRole('listitem').map((item) => item.textContent);

  beforeEach(() => {
    answers['GET session'] = admin('Australia/Sydney');
    answers['GET practices/1'] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    answers[SEE] = details(EMPTY);
    answers['GET practices/1/public-page'] = () => Response.json(NO_PUBLIC_PAGE);
  });

  it('are one step from Home for the Practice Admin only', async () => {
    const page = await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Practice settings' }));
    await pass(0);
    expect(heading()).toBe('Practice settings');
    page.unmount();

    answers['GET session'] = admin(undefined, 'STAFF');
    await open('/practice');
    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'Practice settings' })).toBeNull();
    expect(times(SEE)).toBe(2);
  });

  it('can be asked for again when no answer came', async () => {
    answers[SEE] = unreachable;
    await open('/practice');
    expect(reason()).toMatch(/^The settings can't be shown/);
    answers[SEE] = details(EMPTY);
    await press('Try again');
    expect(valueOf('Name of the practice')).toBe('Invented Clinic');
  });

  /** UNFINISHED. */
  it('can be saved unfinished, and the checklist says what is missing', async () => {
    await open('/practice');
    expect(checklist()).toEqual([
      'Listed phone numberMissing',
      'Practice softwareMissing',
      'State or territoryMissing',
      'Time zoneMissing',
      'ColourMissing',
      'Reply InboxMissing',
      // Nobody needs it, so it is never missing.
      'Public page (optional)Optional',
    ]);
    expect(screen.getByText(/^6 things are still missing/)).toBeTruthy();
    type('Listed phone number', '02 55501234');
    answers[SAVE] = details(EMPTY, {
      version: 2,
      phone: '0255501234',
      missing: EMPTY.missing.slice(1),
    });
    await press('Save the details');

    expect(lastBody(SAVE)).toEqual({
      version: 1,
      name: 'Invented Clinic',
      phone: '02 55501234',
      software: '',
      colour: '',
      noPalette: true,
    });
    expect(screen.getByText('The details are saved.')).toBeTruthy();
    expect(valueOf('Listed phone number')).toBe('(02) 5550 1234');
    expect(checklist()[0]).toBe('Listed phone numberDone');
    // The next time, with the version that is saved now.
    await press('Save the details');
    expect(lastBody(SAVE)).toMatchObject({ version: 2, phone: '(02) 5550 1234' });
  });

  /** STATE_ZONE. */
  it('fill in the usual time zone of a state, which can be changed', async () => {
    await open('/practice');
    type('State or territory', 'NSW');
    expect(valueOf('Time zone')).toBe('Australia/Sydney');
    // Still not chosen by the person.
    type('State or territory', 'QLD');
    expect(valueOf('Time zone')).toBe('Australia/Brisbane');
    type('Time zone', 'Australia/Lindeman');
    type('State or territory', 'NSW');
    expect(valueOf('Time zone')).toBe('Australia/Lindeman');

    answers[SAVE] = details(FULL);
    await press('Save the details');
    expect(lastBody(SAVE)).toMatchObject({ state: 'NSW', timeZone: 'Australia/Lindeman' });
  });

  it.each([
    ['NSW', 'Australia/Sydney'],
    ['VIC', 'Australia/Melbourne'],
    ['QLD', 'Australia/Brisbane'],
    ['SA', 'Australia/Adelaide'],
    ['WA', 'Australia/Perth'],
    ['TAS', 'Australia/Hobart'],
    ['ACT', 'Australia/Sydney'],
    ['NT', 'Australia/Darwin'],
  ])('know the usual time zone of %s', async (state, zone) => {
    await open('/practice');
    type('State or territory', state);
    expect(valueOf('Time zone')).toBe(zone);
    expect(screen.queryByText(/Yours is another one/)).toBeNull();
  });

  it('keep a time zone that was saved before, and offer the usual one', async () => {
    answers[SEE] = details(FULL);
    await open('/practice');
    expect(screen.queryByText(/Yours is another one/)).toBeNull();
    type('State or territory', 'QLD');
    expect(valueOf('Time zone')).toBe('Australia/Sydney');
    expect(screen.getByText(/^Most of Queensland uses the time zone Brisbane\./)).toBeTruthy();

    await press('Use Brisbane');
    expect(valueOf('Time zone')).toBe('Australia/Brisbane');
    expect(document.activeElement).toBe(screen.getByLabelText('Time zone'));
    expect(screen.queryByText(/Yours is another one/)).toBeNull();
  });

  it('use a saved time zone at once, also when an older answer comes later', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    expect(screen.getByText(/works until 1:05\spm\./)).toBeTruthy();
    const olderAnswer = later('GET session');
    await pass(3000);
    type('Time zone', 'Australia/Brisbane');
    answers[SAVE] = details(WAITING, { version: 6, timeZone: 'Australia/Brisbane' });
    // The page asks again after saving. Only the question from before gets an answer.
    answers['GET session'] = never;
    await press('Save the details');
    expect(screen.getByText(/works until 12:05\spm\./)).toBeTruthy();
    await olderAnswer(admin('Australia/Sydney'));
    expect(screen.getByText(/works until 12:05\spm\./)).toBeTruthy();

    answers['GET session'] = admin('Australia/Perth');
    await pass(3000);
    expect(screen.getByText(/works until 10:05\sam\./)).toBeTruthy();

    // A practice that has chosen none still has one in use, and only the server knows which.
    answers[SAVE] = details(WAITING, { version: 7, timeZone: null });
    await press('Save the details');
    expect(screen.getByText(/works until 10:05\sam\./)).toBeTruthy();
  });

  /** Each part of the page keeps what it owns, whatever comes last. */
  it('show nothing older when two answers overlap', async () => {
    answers[SEE] = details(WAITING, { software: undefined, missing: ['SOFTWARE', 'REPLY_INBOX'] });
    await open('/practice');
    const saved = later(SAVE);
    const confirmed = later(CONFIRM);
    type('Practice software', 'Invented Software');
    await press('Save the details');
    type('Code from the email', '123456');
    await press('Confirm the address');
    await confirmed(details(CONFIRMED, { software: undefined, missing: ['SOFTWARE'] }));
    await saved(details(WAITING, { version: 6 }));

    expect(screen.getByText('In use: replies@clinic.example')).toBeTruthy();
    expect(screen.queryByLabelText('Code from the email')).toBeNull();
    expect(screen.getByText('Everything is filled in.')).toBeTruthy();
    expect(valueOf('Practice software')).toBe('Invented Software');
  });

  /** Both parts bring the standing. The newest counts, wherever it comes from. */
  it('show what the checks say in the newest answer of either part', async () => {
    const checked = { version: 3, checked: true, stopped: false, changed: [] };
    const stopped = { version: 4, checked: false, stopped: true, changed: ['REPLY_INBOX'] };
    const isStopped = () =>
      screen.queryByText(/^Your practice can't send at the moment\./) !== null;
    answers[SEE] = details(WAITING, { check: checked });
    await open('/practice');
    expect(isStopped()).toBe(false);

    const saved = later(SAVE);
    await press('Save the details');
    type('Code from the email', '123456');
    answers[CONFIRM] = details(CONFIRMED, { check: stopped });
    await press('Confirm the address');
    expect(isStopped()).toBe(true);
    // An older answer changes nothing.
    await saved(details(CONFIRMED, { check: checked }));
    expect(isStopped()).toBe(true);

    // Checked again meanwhile, with the same version.
    answers[SAVE] = details(CONFIRMED, { check: { ...checked, version: 4 } });
    await press('Save the details');
    expect(isStopped()).toBe(false);
  });

  it.each([
    ['NAME_MISSING', 'Name of the practice', /Fill in the name/],
    ['NAME_TOO_LONG', 'Name of the practice', /too long/],
    ['PHONE_WRONG', 'Listed phone number', /not a complete Australian phone number/],
    ['SOFTWARE_TOO_LONG', 'Practice software', /too long/],
    ['COLOUR_WRONG', 'Colour', /not a colour/],
  ])('say beside the field what to correct: %s', async (detail, label, words) => {
    await open('/practice');
    type(label, 'invented');
    answers[SAVE] = wrong(detail);
    await press('Save the details');

    const field = screen.getByLabelText(label);
    expect(described(label)).toMatch(words);
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(document.activeElement).toBe(field);
    expect(valueOf(label)).toBe('invented');
  });

  it('say everything that must be corrected at once, and go to the first', async () => {
    await open('/practice');
    answers[SAVE] = wrong('PHONE_WRONG', 'SOFTWARE_TOO_LONG', 'COLOUR_WRONG');
    await press('Save the details');
    expect(described('Listed phone number')).toMatch(/not a complete Australian/);
    expect(described('Practice software')).toMatch(/too long/);
    expect(described('Colour')).toMatch(/not a colour/);
    expect(document.activeElement).toBe(screen.getByLabelText('Listed phone number'));

    answers[SAVE] = wrong('COLOUR_WRONG');
    await press('Save the details');
    expect(described('Practice software')).not.toMatch(/too long/);
    expect(document.activeElement).toBe(screen.getByLabelText('Colour'));
  });

  /** TWO_EDITORS. */
  it('lose nothing when somebody else saved first', async () => {
    answers[SEE] = details(FULL);
    await open('/practice');
    type('Listed phone number', '0491 570 006');
    type('Practice software', 'My Software');
    answers[SAVE] = problem(409, 'details-changed');
    answers[SEE] = details(FULL, { version: 6, state: 'VIC', software: 'Their Software' });
    await press('Save the details');

    expect(reason()).toMatch(/^Nothing was saved yet, because somebody else saved/);
    expect(reason()).toMatch(/They saved: Practice software: Their Software\.$/);
    expect(document.activeElement?.textContent).toBe(reason());
    expect(valueOf('Listed phone number')).toBe('0491 570 006');
    expect(valueOf('Practice software')).toBe('My Software');
    expect(valueOf('State or territory')).toBe('VIC');

    answers[SAVE] = details(FULL, { version: 7 });
    await press('Save the details');
    expect(lastBody(SAVE)).toMatchObject({
      version: 6,
      phone: '0491 570 006',
      software: 'My Software',
      state: 'VIC',
    });
    expect(reason()).toBe('');
  });

  it('keep what is typed while they are being sent, and are sent once at a time', async () => {
    await open('/practice');
    let answer: (response: Response) => void = () => undefined;
    answers[SAVE] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    type('Practice software', 'Invented Software');
    await press('Save the details');
    await press('Saving…');
    type('Name of the practice', 'Newer Name');
    answer(details(EMPTY, { version: 2, software: 'Invented Software' })());
    await pass(0);

    expect(times(SAVE)).toBe(1);
    expect(valueOf('Name of the practice')).toBe('Newer Name');
    expect(valueOf('Practice software')).toBe('Invented Software');
  });

  it.each<[string, Answer, RegExp]>([
    ['no answer came', unreachable, /^There is a problem, and it may have worked/],
    ['it is suspended', problem(403, 'practice-suspended'), /your practice is suspended/],
  ])('say so when %s, and keep what was typed', async (_, answer, words) => {
    await open('/practice');
    type('Practice software', 'Invented Software');
    answers[SAVE] = answer;
    await press('Save the details');

    expect(reason()).toMatch(words);
    expect(valueOf('Practice software')).toBe('Invented Software');
  });

  it.each(['Save the details', 'Send the code'])(
    'lead to the sign-in page after the end of the session: %s',
    async (button) => {
      await open('/practice');
      answers[SAVE] = signedOut;
      answers[INBOX] = signedOut;
      answers['GET session'] = signedOut;
      await press(button);
      expect(heading()).toBe('Sign in');
    },
  );

  /** LOW_CONTRAST: the shades themselves are tested in ui-tokens. */
  it('show what becomes of a colour, typed or picked', async () => {
    const page = await open('/practice');
    const shades = () =>
      [...page.container.querySelectorAll<HTMLElement>('[data-preview]')].map((one) => [
        one.style.getPropertyValue('color-scheme'),
        one.style.getPropertyValue('--act'),
      ]);
    expect(screen.getByText(/^How it looks with our colour/)).toBeTruthy();
    // By name, so that it is Lavender whatever palette this person has.
    const ours = LAVENDER_COLOURS['--act'];
    expect(shades().map(([, act]) => act)).toEqual([ours, ours]);

    type('Colour', 'FFFF00');
    expect(screen.getByText(/a darker or lighter shade of it is used/)).toBeTruthy();
    expect(valueOf('Or pick it here')).toMatch(/^.ffff00$/);
    const [light, dark] = shades();
    // Yellow stays on dark, and becomes darker on light.
    expect(light?.[1]).toMatch(/^light-dark\(.(?!ffff00)[\da-f]{4}00, .ffff00\)$/);
    expect(dark?.[1]).toBe(light?.[1]);

    type('Or pick it here', valueOf('Or pick it here').replace('ffff00', '00ffff'));
    expect(valueOf('Colour')).toMatch(/^.00ffff$/);
    type('Colour', '00ff');
    expect(shades().map(([, act]) => act)).toEqual([ours, ours]);
  });

  /** PRACTICE (Story 8.1). */
  it('have the palette for the screens of the team, apart from the colour for patients', async () => {
    const label = "Colours of your team's screens";
    await open('/practice');
    /** Beside the list, and only for the eyes, because the list has its name. */
    const picture = () => {
      const place = screen.getByLabelText(label).parentElement?.querySelector('svg');
      expect(place?.getAttribute('aria-hidden')).toBe('true');
      return place?.dataset.palette;
    };
    expect(picture()).toBe('lavender');
    expect(valueOf(label)).toBe('');
    expect(described(label)).toMatch(/Patients and old practices never see it/);
    expect(checklist().join()).not.toContain(label);
    type(label, 'sea');
    expect(picture()).toBe('sea');
    answers[SAVE] = details(EMPTY, { version: 2, palette: 'SEA' });
    await press('Save the details');
    expect(lastBody(SAVE)).toMatchObject({ version: 1, colour: '', palette: 'SEA' });
    expect(valueOf(label)).toBe('sea');

    // Somebody else chose another one meanwhile.
    type(label, '');
    answers[SAVE] = problem(409, 'details-changed');
    answers[SEE] = details(EMPTY, { version: 3, palette: 'MANGO' });
    await press('Save the details');
    expect(lastBody(SAVE)).toMatchObject({ version: 2, noPalette: true });
    expect(lastBody(SAVE)).not.toHaveProperty('palette');
    expect(reason()).toContain(`They saved: ${label}: Mango.`);
    expect(valueOf(label)).toBe('');
  });

  /** CODE_OK. */
  it('use a new Reply Inbox only after its code was entered', async () => {
    answers[SEE] = details(FULL);
    await open('/practice');
    expect(screen.getByText(/Choose one that several people read/)).toBeTruthy();
    type('Email address of the Reply Inbox', 'replies@clinic.example');
    answers[INBOX] = details(WAITING);
    await press('Send the code');

    expect(lastBody(INBOX)).toEqual({ address: 'replies@clinic.example' });
    const news = 'A code is on its way to replies@clinic.example.';
    expect(document.activeElement?.textContent).toBe(news);
    expect(screen.getByText(/^Not in use yet, waiting for its code/)).toBeTruthy();
    // In the time zone of the practice.
    expect(screen.getByText(/The newest code works until 1:05\spm\./)).toBeTruthy();
    expect(checklist().at(-2)).toBe('Reply InboxMissing');

    type('Code from the email', '123 456');
    answers[CONFIRM] = details(CONFIRMED);
    await press('Confirm the address');
    expect(lastBody(CONFIRM)).toEqual({ inbox: 'inbox-1', code: '123456' });
    expect(document.activeElement?.textContent).toBe(
      'replies@clinic.example is your Reply Inbox now.',
    );
    expect(screen.getByText('In use: replies@clinic.example')).toBeTruthy();
    expect(screen.queryByLabelText('Code from the email')).toBeNull();
    expect(checklist().at(-2)).toBe('Reply InboxDone');
    expect(screen.getByText('Everything is filled in.')).toBeTruthy();
  });

  it('say what to correct in the address', async () => {
    await open('/practice');
    type('Email address of the Reply Inbox', 'replies');
    answers[INBOX] = problem(422, 'email-wrong');
    await press('Send the code');
    expect(described('Email address of the Reply Inbox')).toMatch(/not a complete email address/);
    expect(valueOf('Email address of the Reply Inbox')).toBe('replies');
  });

  /** CODE_BAD. */
  it('say why a code was refused and what to do', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    type('Code from the email', '000000');
    answers[CONFIRM] = problem(422, 'wrong-code');
    await press('Confirm the address');
    expect(described('Code from the email')).toMatch(/This code is wrong/);

    const dead = { ...WAITING.newReplyInbox, codeWorksUntil: undefined };
    for (const [code, state, words] of [
      ['code-too-old', 'TOO_OLD', /^This code is too old\. Send another one/],
      ['too-many-tries', 'TOO_MANY_TRIES', /^There were too many wrong tries/],
    ] as const) {
      answers[CONFIRM] = problem(422, code);
      answers[SEE] = details(WAITING, { newReplyInbox: { ...dead, codeState: state } });
      await press('Confirm the address');
      expect(reason()).toMatch(words);
      expect(screen.getByText(/No code works any more/)).toBeTruthy();
    }

    answers[CONFIRM] = problem(409, 'details-changed');
    answers[SEE] = details(CONFIRMED);
    await press('Confirm the address');
    expect(reason()).toMatch(/^Nothing was changed, because the Reply Inbox was changed/);
    expect(screen.getByText('In use: replies@clinic.example')).toBeTruthy();
  });

  /** CODE_LIMIT. */
  it('say when the next code can be sent', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    answers[ANOTHER] = details(WAITING, {
      newReplyInbox: { ...WAITING.newReplyInbox, codesSent: 2 },
    });
    await press('Send another code');
    expect(lastBody(ANOTHER)).toEqual({ inbox: 'inbox-1', codesSent: 1 });

    answers[ANOTHER] = () =>
      Response.json(
        { type: 'about:blank', status: 429, code: 'code-limit', nextAt: '2027-01-15T03:29:01.25Z' },
        { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
      );
    await press('Send another code');
    expect(lastBody(ANOTHER)).toEqual({ inbox: 'inbox-1', codesSent: 2 });
    expect(reason()).toMatch(/^No code was sent.* the next one at 2:30\spm\./);
  });

  it('announce a code only when one was sent', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    await press('Use another address');
    type('Email address of the Reply Inbox', 'replies@clinic.example');
    answers[INBOX] = details(WAITING);
    await press('Send the code');
    expect(document.activeElement?.textContent).toMatch(
      /^The code that was sent to replies@clinic\.example before still works until 1:05\spm/,
    );
    expect(screen.queryByText(/on its way/)).toBeNull();

    // None works, so the same address gets a new one.
    await press('Use another address');
    type('Email address of the Reply Inbox', 'replies@clinic.example');
    answers[INBOX] = details(WAITING, {
      newReplyInbox: { ...WAITING.newReplyInbox, codesSent: 2 },
    });
    await press('Send the code');
    expect(document.activeElement?.textContent).toMatch(/^A code is on its way/);

    // Confirmed in another window.
    answers[ANOTHER] = details(CONFIRMED);
    await press('Send another code');
    expect(document.activeElement?.textContent).toBe(
      'replies@clinic.example is your Reply Inbox now.',
    );
  });

  it('send no other code to an address that can not get it', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    answers[ANOTHER] = problem(409, 'address-hopeless');
    answers[SEE] = details(WAITING, {
      newReplyInbox: { ...WAITING.newReplyInbox, emailState: 'COMPLAINT' },
    });
    await press('Send another code');
    expect(reason()).toMatch(/^No other code was sent/);
    expect(screen.getByText(/marked as spam\. No other code can be sent/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Send another code' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Use another address' })).toBeTruthy();
  });

  it('give up an address that waits', async () => {
    answers[SEE] = details(CONFIRMED, {
      newReplyInbox: { ...WAITING.newReplyInbox, id: 'inbox-2', address: 'desk@clinic.example' },
    });
    await open('/practice');
    answers[WITHDRAW] = details(CONFIRMED);
    await press('Give up this address');
    expect(lastBody(WITHDRAW)).toEqual({ inbox: 'inbox-2' });
    expect(document.activeElement?.textContent).toMatch(/^desk@clinic\.example is given up\./);
    expect(screen.queryByLabelText('Code from the email')).toBeNull();
    expect(screen.getByText('In use: replies@clinic.example')).toBeTruthy();
  });

  it('can close the form for another address', async () => {
    answers[SEE] = details(CONFIRMED);
    await open('/practice');
    await press('Use another address');
    type('Email address of the Reply Inbox', 'desk@clinic.example');
    await press('Close without changing it');
    expect(screen.queryByLabelText('Email address of the Reply Inbox')).toBeNull();
    expect(document.activeElement).toBe(
      screen.getByRole('button', { name: 'Use another address' }),
    );
    await press('Use another address');
    expect(valueOf('Email address of the Reply Inbox')).toBe('');
    expect(times(INBOX)).toBe(0);
  });

  it('show what happened to the email', async () => {
    answers[SEE] = details(WAITING);
    await open('/practice');
    answers[SEE] = details(WAITING, {
      newReplyInbox: { ...WAITING.newReplyInbox, emailState: 'NO_MAILBOX' },
    });
    type('Code from the email', '123');
    await press('Check the email again');
    expect(valueOf('Code from the email')).toBe('123');
    expect(document.activeElement?.textContent).toMatch(/there is no such mailbox/);
  });

  /** INBOX_CHANGED. */
  it('take another address while one is in use, and name the one that was shown', async () => {
    answers[SEE] = details(CONFIRMED);
    await open('/practice');
    await press('Use another address');
    expect(document.activeElement).toBe(screen.getByLabelText('Email address of the Reply Inbox'));
    type('Email address of the Reply Inbox', 'desk@clinic.example');
    answers[INBOX] = details(CONFIRMED, {
      newReplyInbox: { ...WAITING.newReplyInbox, id: 'inbox-2', address: 'desk@clinic.example' },
    });
    await press('Send the code');
    expect(lastBody(INBOX)).toEqual({ address: 'desk@clinic.example', seen: 'inbox-1' });
    expect(screen.getByText('In use: replies@clinic.example')).toBeTruthy();

    await press('Use another address');
    type('Email address of the Reply Inbox', 'replies@clinic.example');
    answers[INBOX] = details(CONFIRMED);
    await press('Send the code');
    expect(lastBody(INBOX)).toEqual({ address: 'replies@clinic.example', seen: 'inbox-2' });
    expect(document.activeElement?.textContent).toBe(
      'replies@clinic.example stays your Reply Inbox.',
    );
  });

  /** DAYLIGHT_SAVING. */
  it.each([
    ['Australia/Brisbane', '2027-01-15T02:00:00Z', '12:05'],
    ['Australia/Brisbane', '2027-07-15T02:00:00Z', '12:05'],
    ['Australia/Sydney', '2027-01-15T02:00:00Z', '1:05'],
    ['Australia/Sydney', '2027-07-15T02:00:00Z', '12:05'],
  ])('decide the times on every page: %s at %s', async (zone, moment, time) => {
    vi.setSystemTime(new Date(moment));
    answers['GET session'] = admin(zone, 'STAFF', 300);
    await open('/');
    expect(status()).toMatch(new RegExp(`^You will be signed out at ${time}\\spm\\.`));
  });
});

describe('the end of a session', () => {
  const time = (milliseconds: number) =>
    new Date(Date.now() + milliseconds).toLocaleTimeString('en-AU', {
      hour: 'numeric',
      minute: '2-digit',
    });

  /** WARNING. The server says less each time, as a real one does. */
  function lasts(seconds: number) {
    const end = Date.now() + seconds * 1000;
    answers['GET session'] = () =>
      session('SIGNED_IN', Math.max(0, Math.floor((end - Date.now()) / 1000)))();
  }

  it('is announced ten minutes before, once', async () => {
    lasts(603);
    const end = time(603_000);
    await open('/');
    expect(status()).toBe('');
    await pass(4000);
    const words = `You will be signed out at ${end}. Finish what you are doing, then sign in again.`;
    expect(status()).toBe(words);
    // The same words stay, or a screen reader would repeat them.
    await pass(120_000);
    expect(status()).toBe(words);
    expect(heading()).toBe('Home');
  });

  it('comes also when the server can not be reached, and leaves nothing on the screen', async () => {
    lasts(60);
    await open('/security');
    type('Password', 'an invented password');
    answers['GET session'] = unreachable;
    await pass(30_000);
    expect(status()).toMatch(/^There is a problem.* You will be signed out at/);
    answers['GET status'] = unreachable;
    answers['GET remembered-computers'] = unreachable;
    await pass(30_000);

    expect(heading()).toBe('FilesAcross');
    expect(screen.queryByLabelText('Password')).toBeNull();
    await pass(60_000);
    expect(heading()).toBe('FilesAcross');

    answers['GET session'] = signedOut;
    await pass(3000);
    expect(heading()).toBe('Sign in');
    expect(valueOf('Password')).toBe('');
  });

  it('is noticed after the computer slept', async () => {
    lasts(3600);
    await open('/');
    answers['GET session'] = unreachable;
    vi.setSystemTime(Date.now() + 3_600_000);
    await pass(1000);
    expect(heading()).toBe('FilesAcross');
    expect(screen.queryByRole('button', { name: 'Sign out' })).toBeNull();
    answers['GET session'] = signedOut;
    await pass(3000);
    expect(heading()).toBe('Sign in');
  });

  it('is only what the server says when the clock of the computer jumps', async () => {
    answers['GET session'] = session('SIGNED_IN', 3600);
    await open('/');
    answers['GET session'] = unreachable;
    vi.setSystemTime(Date.now() + 2 * 3_600_000);
    await pass(1000);
    expect(heading()).toBe('FilesAcross');

    answers['GET session'] = session('SIGNED_IN', 3590);
    await pass(3000);
    expect(heading()).toBe('Home');
    expect(status()).toBe('');
    await pass(60_000);
    expect(heading()).toBe('Home');
  });

  it('hides the page in the last second', async () => {
    answers['GET session'] = session('SIGNED_IN', 60);
    await open('/');
    answers['GET session'] = session('SIGNED_IN', 0);
    await pass(3000);
    expect(heading()).toBe('FilesAcross');
  });
});

describe('light or dark', () => {
  const FAILED = /your choice between light and dark may not be saved/;
  /** What the server has. Every person has their own. */
  let stored: { mode: string; version: number };
  let email: string;

  beforeEach(() => {
    stored = { mode: 'SYSTEM', version: 0 };
    email = 'robin@clinic.example';
    localStorage.clear();
    delete document.documentElement.dataset.mode;
    answers['GET session'] = () =>
      Response.json({
        role: 'STAFF',
        state: 'SIGNED_IN',
        email,
        ...PALETTE,
        mode: stored.mode,
        modeVersion: stored.version,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    answers['POST mode'] = save;
  });

  /** As Modes.choose decides it, for the last press that came. */
  const save = () => {
    const press = asked.filter(({ what }) => what === 'POST mode').at(-1)?.body;
    const { email: whose, mode, version } = press as typeof stored & { email: string };
    if (whose !== email) {
      return problem(409, 'mode-changed')();
    }
    if (version === stored.version) {
      stored = { mode, version: version + 1 };
    } else if (mode !== stored.mode) {
      return problem(409, 'mode-changed')();
    }
    return Response.json(stored);
  };
  /** The page itself. Without a name it follows the computer. */
  const shown = () => document.documentElement.dataset.mode ?? 'system';
  const chosen = () =>
    within(screen.getByRole('group', { name: 'Light or dark' })).getByRole<HTMLInputElement>(
      'radio',
      { checked: true },
    ).labels?.[0];
  const choose = (name: string) => {
    fireEvent.click(screen.getByLabelText(name));
  };
  const saved = () =>
    asked
      .filter(({ what }) => what === 'POST mode')
      .map(({ body }) => (body as typeof stored).mode);
  /** An answer that comes when the test says so. */
  function later(answer: Answer) {
    let give = (): void => undefined;
    answers['POST mode'] = () =>
      new Promise<Response>((resolve) => {
        give = () => {
          resolve(answer());
        };
      });
    return async () => {
      give();
      await pass(0);
    };
  }

  it('is System for a new account', async () => {
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Colours' }));

    expect(heading()).toBe('Colours');
    expect(chosen()?.textContent).toBe('System');
    expect(shown()).toBe('system');
    expect(
      within(screen.getByRole('group', { name: 'Light or dark' })).getAllByRole('radio'),
    ).toHaveLength(3);
  });

  it.each([
    ['Dark', 'dark', 'DARK'],
    ['Light', 'light', 'LIGHT'],
  ])('%s shows at once, and is saved', async (name, mode, sent) => {
    const answer = later(save);
    await open('/appearance');
    choose(name);
    expect(shown()).toBe(mode);
    await pass(0);
    expect(saved()).toEqual([sent]);
    expect(status()).toBe('');
    await answer();

    expect(stored).toEqual({ mode: sent, version: 1 });
    expect(chosen()?.textContent).toBe(name);
    // Only the name, and nothing about the person.
    expect(Object.entries(localStorage)).toEqual([['mode', mode]]);
    choose('System');
    await pass(0);
    expect(shown()).toBe('system');
  });

  it('is on another computer what the account has', async () => {
    stored = { mode: 'DARK', version: 4 };
    localStorage.setItem('mode', 'light');
    await open('/');

    expect(shown()).toBe('dark');
    expect(localStorage.getItem('mode')).toBe('dark');
  });

  it('is there while the sign-in still misses a step', async () => {
    answers['GET session'] = () =>
      Response.json({
        ...{ role: 'STAFF', state: 'SAVE_CODES', ...PALETTE, mode: 'DARK', modeVersion: 1 },
        ...{ endsInSeconds: 600, warnInSeconds: 0 },
      });
    await open('/');
    expect(shown()).toBe('dark');
  });

  it('belongs to each person, also on a shared computer', async () => {
    stored = { mode: 'DARK', version: 4 };
    await open('/');
    const other = answers['GET session'];
    answers['GET session'] = signedOut;
    await pass(3000);
    // Nobody is known here, so it stays as it was.
    expect(heading()).toBe('Sign in');
    expect(shown()).toBe('dark');

    stored = { mode: 'LIGHT', version: 0 };
    email = 'lee@clinic.example';
    if (other) answers['GET session'] = other;
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(heading()).toBe('Home');
    expect(shown()).toBe('light');
    expect(localStorage.getItem('mode')).toBe('light');
  });

  it.each<[string, Answer]>([
    ['the server has a problem', problem(503, 'database-unavailable')],
    ['the server is unreachable', unreachable],
    ['a page comes back', () => new Response('<html></html>')],
  ])('goes back to the stored one when %s, and says so', async (_, answer) => {
    stored = { mode: 'LIGHT', version: 2 };
    await open('/appearance');
    answers['POST mode'] = answer;
    choose('Dark');
    await pass(0);

    expect(status()).toMatch(FAILED);
    expect(shown()).toBe('light');
    expect(chosen()?.textContent).toBe('Light');
    expect(localStorage.getItem('mode')).toBe('light');
    // It stays until the next try, or until somebody leaves the page.
    await pass(6000);
    expect(status()).toMatch(FAILED);
    answers['POST mode'] = save;
    choose('Dark');
    await pass(0);
    expect(status()).toBe('');
    expect(shown()).toBe('dark');
  });

  it('forgets the message on another page', async () => {
    await open('/appearance');
    answers['POST mode'] = unreachable;
    choose('Dark');
    await pass(0);
    expect(status()).toMatch(FAILED);
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    expect(status()).toBe('');
  });

  it('notices that it was saved although the answer was lost', async () => {
    await open('/appearance');
    answers['POST mode'] = () => {
      save();
      return Promise.reject(new TypeError('failed'));
    };
    choose('Dark');
    await pass(0);
    expect(status()).toMatch(FAILED);
    expect(shown()).toBe('system');
    await pass(3000);
    expect(status()).toBe('');
    expect(shown()).toBe('dark');
  });

  it('sends one at a time, and the last press wins', async () => {
    const answer = later(save);
    await open('/appearance');
    choose('Dark');
    await pass(0);
    choose('Light');
    choose('System');
    choose('Light');
    await pass(0);
    expect(saved()).toEqual(['DARK']);
    expect(shown()).toBe('light');
    await answer();
    expect(saved()).toEqual(['DARK', 'LIGHT']);
    expect(shown()).toBe('light');
    await answer();
    expect(saved()).toEqual(['DARK', 'LIGHT']);
    expect(stored).toEqual({ mode: 'LIGHT', version: 2 });
    expect(shown()).toBe('light');
    expect(status()).toBe('');
  });

  it('does not go back because of an older answer about the session', async () => {
    await open('/appearance');
    const { mode, version } = stored;
    let give = (): void => undefined;
    const usual = answers['GET session'];
    answers['GET session'] = () =>
      new Promise<Response>((resolve) => {
        give = () => {
          resolve(
            Response.json({
              ...{ role: 'STAFF', state: 'SIGNED_IN', ...PALETTE },
              ...{ email, mode, modeVersion: version },
              ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
            }),
          );
        };
      });
    await pass(3000);
    choose('Dark');
    await pass(0);
    give();
    await pass(0);
    expect(stored.mode).toBe('DARK');
    expect(shown()).toBe('dark');
    expect(chosen()?.textContent).toBe('Dark');
    if (usual) answers['GET session'] = usual;
  });

  it('follows a choice in another window', async () => {
    await open('/appearance');
    stored = { mode: 'DARK', version: 1 };
    await pass(3000);
    expect(shown()).toBe('dark');
    expect(chosen()?.textContent).toBe('Dark');
  });

  it('is saved also when another window was quicker', async () => {
    await open('/appearance');
    stored = { mode: 'DARK', version: 1 };
    choose('Light');
    await pass(0);
    expect(saved()).toEqual(['LIGHT', 'LIGHT']);
    expect(stored).toEqual({ mode: 'LIGHT', version: 2 });
    expect(shown()).toBe('light');
    expect(status()).toBe('');
  });

  it('gives up when other windows are always quicker', async () => {
    await open('/appearance');
    answers['POST mode'] = () => {
      stored = { mode: 'DARK', version: stored.version + 1 };
      return problem(409, 'mode-changed')();
    };
    choose('Light');
    await pass(0);
    expect(saved()).toEqual(['LIGHT', 'LIGHT', 'LIGHT']);
    expect(status()).toMatch(FAILED);
    expect(shown()).toBe('dark');
  });

  it.each([0, 1])(
    'is not given to somebody else who signed in meanwhile, with version %i',
    async (version) => {
      await open('/appearance');
      stored = { mode: 'SYSTEM', version };
      email = 'lee@clinic.example';
      choose('Dark');
      await pass(0);
      expect(saved()).toEqual(['DARK']);
      expect(stored).toEqual({ mode: 'SYSTEM', version });
      await pass(3000);
      expect(shown()).toBe('system');
      expect(status()).toBe('');

      // The next press is of the person who is signed in now.
      choose('Light');
      await pass(0);
      expect(stored).toEqual({ mode: 'LIGHT', version: version + 1 });
    },
  );

  it('is not given to somebody else when it waited for an earlier press', async () => {
    const answer = later(save);
    await open('/appearance');
    choose('Dark');
    await pass(0);
    choose('Light');
    await answer();
    expect(stored).toEqual({ mode: 'DARK', version: 1 });
    // The second press is on its way when somebody else signs in, with the version that it names.
    expect(saved()).toEqual(['DARK', 'LIGHT']);
    stored = { mode: 'SYSTEM', version: 1 };
    email = 'lee@clinic.example';
    await answer();
    expect(stored).toEqual({ mode: 'SYSTEM', version: 1 });
    await pass(3000);
    expect(saved()).toEqual(['DARK', 'LIGHT']);
    expect(shown()).toBe('system');
    expect(status()).toBe('');
  });

  it('leads to the sign-in when the session ends right after another choice', async () => {
    await open('/appearance');
    answers['POST mode'] = problem(409, 'mode-changed');
    answers['GET session'] = signedOut;
    choose('Dark');
    await pass(0);
    expect(heading()).toBe('Sign in');
    expect(status()).toBe('');
    expect(shown()).toBe('system');
  });

  it('gives up when no answer ever comes, and then sends the next press', async () => {
    // The browser measures the wait itself, so here it follows the clock of the test.
    const timeout = vi.spyOn(AbortSignal, 'timeout').mockImplementation((milliseconds) => {
      const end = new AbortController();
      setTimeout(() => {
        end.abort(new DOMException('Too long', 'TimeoutError'));
      }, milliseconds);
      return end.signal;
    });
    try {
      await open('/appearance');
      answers['POST mode'] = () =>
        new Promise((_, reject) => {
          const signal = server.mock.calls.map(([request]) => request).at(-1)?.signal;
          signal?.addEventListener('abort', () => {
            reject(new TypeError('aborted'));
          });
        });
      choose('Dark');
      await pass(19_000);
      expect(shown()).toBe('dark');
      expect(status()).toBe('');
      await pass(1000);
      expect(status()).toMatch(FAILED);
      expect(shown()).toBe('system');
      expect(chosen()?.textContent).toBe('System');

      answers['POST mode'] = save;
      choose('Light');
      await pass(0);
      expect(stored).toEqual({ mode: 'LIGHT', version: 1 });
      expect(status()).toBe('');
      expect(shown()).toBe('light');
    } finally {
      timeout.mockRestore();
    }
  });

  it('leads to the sign-in when the session has ended', async () => {
    await open('/appearance');
    answers['POST mode'] = signedOut;
    answers['GET session'] = signedOut;
    choose('Dark');
    await pass(0);
    expect(heading()).toBe('Sign in');
    expect(shown()).toBe('system');
    expect(status()).toBe('');
  });

  it('works without a place to keep it', async () => {
    const blocked = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    try {
      await open('/appearance');
      choose('Dark');
      await pass(0);
      expect(shown()).toBe('dark');
      expect(stored.mode).toBe('DARK');
      expect(status()).toBe('');
    } finally {
      blocked.mockRestore();
    }
  });
});

describe('the Old Practices', () => {
  const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
  const BASE = `practices/${PRACTICE}/directory`;
  const SEARCH = `POST ${BASE}/search`;
  const CHECK = `POST ${BASE}/entries/check`;
  const ADD = `POST ${BASE}/entries`;
  const WAITING = `GET ${BASE}/calls/waiting`;
  const ENTRY = `GET ${BASE}/entries/harbour`;
  const FIELD = 'Name, suburb or phone number';
  const LISTING = 'Web page that shows the phone number';
  const EMAIL = 'kim@clinic.example';
  const HARBOUR = {
    id: 'harbour',
    name: 'Harbour Medical',
    suburb: 'Nowra',
    state: 'NSW',
    phone: '0255501234',
    listing: 'https://harbour.example/contact',
    emailState: 'NOT_CONFIRMED',
  };
  const overview = {
    oldPractice: HARBOUR,
    address: 'NOT_CONFIRMED',
    missingChecks: [] as string[],
    typedEmail: null,
    needsSecond: false,
    onlyFilesAcross: false,
    changeProposed: false,
    call: null,
  };
  const seen =
    (more: object = {}) =>
    () =>
      Response.json({ ...overview, ...more });
  const waitingCalls =
    (calls: object[] = [], more = false) =>
    () =>
      Response.json({ calls, more, onlyFilesAcross: false });
  const HILL = { ...HARBOUR, id: 'hill', name: 'Invented Hill Clinic', phone: '0255509876' };
  const DETAILS = {
    name: 'Harbour Medical',
    suburb: 'Nowra',
    state: 'NSW',
    phone: '0255501234',
    listing: 'https://harbour.example/contact',
  };
  const found =
    (entries: object[], more = false, tooShort = false, tooLong = false) =>
    () =>
      Response.json({ entries, more, tooShort, tooLong });
  const refused = (status: number, code: string, more: object) => () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
  const person = (role: string, email: string) => () =>
    Response.json({
      role,
      state: 'SIGNED_IN',
      practice: PRACTICE,
      email,
      timeZone: 'Australia/Sydney',
      ...MODE,
      endsInSeconds: 28_800,
      warnInSeconds: 28_200,
    });
  const bodies = (what: string) =>
    asked.filter((one) => one.what === what).map((one) => one.body as Record<string, unknown>);
  const text = () => document.body.textContent;
  async function search(typed: string) {
    type(FIELD, typed);
    await pass(300);
  }
  /** From the search to the form, filled in. */
  async function fillIn() {
    answers[SEARCH] = found([]);
    await open('/old-practices');
    await search('Harbour Medical');
    await press("Add a practice that isn't listed");
    type('Suburb or town', 'Nowra');
    type('State or territory', 'NSW');
    type('Phone number', '(02) 5550 1234');
    type(LISTING, 'https://harbour.example/contact');
  }
  async function review(similar: object[] = [], more = false) {
    await fillIn();
    answers[CHECK] = () => Response.json({ ...DETAILS, similar, more });
    await press('Check before saving');
  }

  beforeEach(() => {
    answers['GET session'] = person('STAFF', EMAIL);
    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    answers[WAITING] = waitingCalls();
    answers[`GET ${BASE}/changes/waiting`] = () => Response.json({ changes: [] });
    answers[ENTRY] = seen();
  });

  it.each(['STAFF', 'PRACTICE_ADMIN'])('are one step from Home for %s', async (role) => {
    answers['GET session'] = person(role, EMAIL);
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Old Practices' }));
    await pass(0);
    expect(heading()).toBe('Old Practices');
  });

  it('are not there for the Super Admin', async () => {
    answers['GET session'] = signedIn;
    await open('/old-practices');
    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'Old Practices' })).toBeNull();
  });

  it('are found while typing, and one is chosen', async () => {
    answers[SEARCH] = found([HARBOUR, HILL]);
    await open('/old-practices');
    type(FIELD, 'harb');
    await pass(100);
    type(FIELD, 'harbor');
    expect(screen.getByText('Searching')).toBeTruthy();
    await pass(300);
    expect(bodies(SEARCH)).toEqual([{ text: 'harbor' }]);
    expect(window.location.href).not.toContain('harb');
    expect(screen.getByText('2 practices were found.').getAttribute('aria-live')).toBe('polite');
    expect(screen.getAllByRole('listitem')[0]?.textContent).toBe(
      'Harbour Medical, Nowra, NSW(02) 5550 1234',
    );

    await press('Harbour Medical, Nowra, NSW');
    expect(heading()).toBe('Old Practice');
    expect(text()).toContain('Email not confirmed');
    const link = screen.getByRole('link', { name: /^https:\/\/harbour\.example\/contact/ });
    expect(link.getAttribute('href')).toBe('https://harbour.example/contact');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');

    await press('Back to the search');
    expect(valueOf(FIELD)).toBe('harbor');
  });

  it('never shows a late answer to an earlier text', async () => {
    let answerFirst: (answer: Response) => void = () => undefined;
    answers[SEARCH] = () => new Promise<Response>((resolve) => (answerFirst = resolve));
    await open('/old-practices');
    await search('hill');
    answers[SEARCH] = found([HARBOUR]);
    await search('harbour');
    answerFirst(found([HILL])());
    await pass(0);
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    expect(text()).toContain('Harbour Medical');

    type(FIELD, ' ');
    await pass(300);
    expect(screen.queryByRole('listitem')).toBeNull();
    expect(times(SEARCH)).toBe(2);
  });

  it('says when there are more, too little was typed, or no answer came', async () => {
    answers[SEARCH] = found([HARBOUR, HILL], true);
    await open('/old-practices');
    await search('med');
    expect(text()).toContain('There are more than these 2.');

    answers[SEARCH] = found([], false, true);
    await search('m');
    expect(text()).toContain('Type at least 3 letters or digits.');
    expect(screen.queryByRole('button', { name: "Add a practice that isn't listed" })).toBeNull();

    answers[SEARCH] = found([], false, false, true);
    await search('m'.repeat(201));
    expect(text()).toContain('This is too long to search for.');
    expect(text()).not.toContain('No practice was found.');
    expect(screen.queryByRole('button', { name: "Add a practice that isn't listed" })).toBeNull();

    answers[SEARCH] = unreachable;
    await search('medical');
    expect(reason()).toMatch(/^The search didn't work/);
    answers[SEARCH] = found([HARBOUR]);
    await press('Try again');
    await pass(300);
    expect(reason()).toBe('');
    expect(text()).toContain('1 practice was found.');

    answers[SEARCH] = problem(403, 'product-off');
    await search('harbour');
    expect(reason()).toMatch(/has stopped new requests/);
  });

  it.each([
    ['Harbour Medical ', 'Harbour Medical', ''],
    ['02 5550 1234', '', '02 5550 1234'],
  ])('offer to add "%s" when nothing is found', async (typed, name, phone) => {
    answers[SEARCH] = found([]);
    await open('/old-practices');
    await search(typed);
    expect(text()).toContain('No practice was found.');
    await press("Add a practice that isn't listed");
    expect(heading()).toBe('Add an Old Practice');
    expect(valueOf('Name of the practice')).toBe(name);
    expect(valueOf('Phone number')).toBe(phone);
  });

  it('offer to add one only when the answer is about what stands in the field', async () => {
    const add = () => screen.queryByRole('button', { name: "Add a practice that isn't listed" });
    answers[SEARCH] = found([HILL]);
    await open('/old-practices');
    await search('hill');
    expect(add()).not.toBeNull();
    type(FIELD, 'hillside');
    expect(add()).toBeNull();
    // The earlier ones can still be chosen, so that the page doesn't jump.
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    answers[SEARCH] = unreachable;
    await pass(300);
    expect(add()).toBeNull();
    answers[SEARCH] = found([]);
    await search('hills');
    expect(add()).not.toBeNull();
  });

  it('are added after a look at exactly what is saved', async () => {
    await review();
    expect(bodies(CHECK)).toEqual([{ ...DETAILS, phone: '(02) 5550 1234', email: '' }]);
    expect(heading()).toBe('Save this Old Practice?');
    expect(times(ADD)).toBe(0);
    expect(text()).toContain('(02) 5550 1234');
    expect(text()).toContain("You can't change or remove it afterwards");

    // Going back keeps everything.
    await press('Go back and correct it');
    expect(valueOf(LISTING)).toBe('https://harbour.example/contact');
    await press('Check before saving');

    answers[ADD] = unreachable;
    await press('Save it');
    expect(reason()).toMatch(/may have been saved although no answer came/);
    answers[ADD] = () => Response.json(HARBOUR);
    await press('Save it');
    expect(heading()).toBe('Old Practice');
    expect(status()).toBe('Harbour Medical is in the list now.');
    expect(text()).toContain('Email not confirmed');
    const [first, second] = bodies(ADD);
    expect(second).toEqual(first);
    expect(first).toEqual({
      form: expect.any(String) as string,
      typedBy: EMAIL,
      details: DETAILS,
      shown: [],
    });
  });

  it('take an email address along to the check, the last look and the saving', async () => {
    await fillIn();
    type('Email address (optional)', 'Rooms@Harbour.example');
    answers[CHECK] = () =>
      Response.json({ ...DETAILS, email: 'rooms@harbour.example', similar: [], more: false });
    await press('Check before saving');
    expect(bodies(CHECK)[0]?.email).toBe('Rooms@Harbour.example');
    expect(text()).toContain('rooms@harbour.example');
    answers[ADD] = () => Response.json(HARBOUR);
    await press('Save it');
    expect(bodies(ADD)[0]?.details).toEqual({ ...DETAILS, email: 'rooms@harbour.example' });
  });

  it('keep the form ID through a correction, and get a new one for the next', async () => {
    await review();
    answers[ADD] = unreachable;
    await press('Save it');
    await press('Go back and correct it');
    await press('Check before saving');
    answers[ADD] = () => Response.json(HARBOUR);
    await press('Save it');
    expect(heading()).toBe('Old Practice');

    await press('Back to the search');
    await pass(300);
    await press("Add a practice that isn't listed");
    await press('Check before saving');
    await press('Save it');
    const [failed, saved, next] = bodies(ADD).map(({ form }) => form);
    expect(saved).toBe(failed);
    expect(next).toEqual(expect.any(String));
    expect(next).not.toBe(saved);
  });

  it('say at each field what is wrong with it', async () => {
    await fillIn();
    answers[CHECK] = refused(422, 'entry-wrong', { wrong: ['NAME_MISSING', 'EMAIL_WRONG'] });
    await press('Check before saving');
    const problemAt = (label: string) => {
      const ids = screen.getByLabelText(label).getAttribute('aria-describedby') ?? '';
      return ids.split(' ').map((id) => document.getElementById(id)?.textContent ?? '');
    };
    expect(problemAt('Name of the practice')).toEqual(['Fill in the name of the practice.']);
    expect(problemAt('Email address (optional)')).toContain(
      'This is not a complete email address. Correct it, or leave it out.',
    );
    expect(screen.getByLabelText('Suburb or town').getAttribute('aria-describedby')).toBeNull();
    expect(document.activeElement).toBe(screen.getByLabelText('Name of the practice'));
  });

  it('lead back to the form when something is wrong only when it is saved', async () => {
    await review();
    answers[ADD] = refused(422, 'entry-wrong', { wrong: ['SUBURB_TOO_LONG'] });
    await press('Save it');
    expect(heading()).toBe('Add an Old Practice');
    expect(status()).toBe('Nothing was saved. Correct what is marked below.');
    expect(text()).toContain('This is too long. Use 200 characters at most.');
    expect(valueOf(LISTING)).toBe('https://harbour.example/contact');
    await press('Check before saving');
    expect(heading()).toBe('Save this Old Practice?');
    expect(status()).toBe('');
  });

  it('say that nothing was saved when it took too long', async () => {
    await review();
    answers[ADD] = problem(503, 'temporarily-unavailable');
    await press('Save it');
    expect(reason()).toBe('Nothing was saved, because it took too long. Please try again.');
    answers[ADD] = () => Response.json(HARBOUR);
    await press('Save it');
    expect(heading()).toBe('Old Practice');
  });

  it.each([
    ['practice-suspended', /your practice is suspended/],
    ['product-off', /has stopped new requests/],
  ])('say the reason for %s while checking and while saving', async (code, why) => {
    await fillIn();
    answers[CHECK] = problem(403, code);
    await press('Check before saving');
    expect(heading()).toBe('Add an Old Practice');
    expect(reason()).toMatch(why);
    answers[CHECK] = () => Response.json({ ...DETAILS, similar: [], more: false });
    await press('Check before saving');
    answers[ADD] = problem(403, code);
    await press('Save it');
    expect(heading()).toBe('Save this Old Practice?');
    expect(reason()).toMatch(why);
  });

  it('say when more look like the new one than are shown', async () => {
    await review([HILL], true);
    const more = /^More practices look like yours than these 1\./;
    const before = (one: Element, other: Element) =>
      one.compareDocumentPosition(other) & Node.DOCUMENT_POSITION_FOLLOWING;
    const save = () => screen.getByRole('button', { name: 'It is none of these: save it' });
    expect(before(screen.getByText(more), save())).toBeTruthy();
    answers[ADD] = refused(409, 'entry-similar', { entries: [HARBOUR, HILL], more: false });
    await press('It is none of these: save it');
    expect(text()).not.toContain('More practices look like yours');
    answers[ADD] = refused(409, 'entry-similar', { entries: [HARBOUR, HILL], more: true });
    await press('It is none of these: save it');
    expect(text()).toContain('More practices look like yours than these 2.');
  });

  it('name everything wrong together, and go to the first', async () => {
    await fillIn();
    answers[CHECK] = refused(422, 'entry-wrong', { wrong: ['SUBURB_MISSING', 'LISTING_WRONG'] });
    await press('Check before saving');
    expect(heading()).toBe('Add an Old Practice');
    expect(document.activeElement).toBe(screen.getByLabelText('Suburb or town'));
    expect(text()).toContain('Fill in the suburb or town.');
    expect(text()).toContain('It must start with https://.');

    answers[CHECK] = unreachable;
    await press('Check before saving');
    expect(reason()).toMatch(/Nothing was saved/);
  });

  it('that look like the new one are shown first, and one can be chosen', async () => {
    await review([HILL]);
    expect(screen.getByText('Is this the clinic you mean?')).toBeTruthy();
    // Another practice added one meanwhile.
    answers[ADD] = refused(409, 'entry-similar', { entries: [HARBOUR, HILL], more: false });
    await press('It is none of these: save it');
    expect(bodies(ADD)[0]?.shown).toEqual(['hill']);
    expect(reason()).toMatch(/^Nothing was saved yet/);
    expect(document.activeElement?.textContent).toBe(reason());
    answers[ADD] = never;
    await press('It is none of these: save it');
    expect(bodies(ADD)[1]?.shown).toEqual(['harbour', 'hill']);
    cleanup();

    await review([HARBOUR]);
    await press('Use Harbour Medical, Nowra, NSW');
    expect(heading()).toBe('Old Practice');
    expect(status()).toBe('');
    expect(times(ADD)).toBe(2);
  });

  it('say what an earlier try had saved, and when there were too many', async () => {
    await review();
    answers[ADD] = refused(429, 'entry-limit', { nextAt: '2026-12-25T01:00:00Z' });
    await press('Save it');
    expect(reason()).toMatch(/You can add the next one at 12:00\spm on 25 December 2026\.$/);
    answers[ADD] = refused(409, 'form-used', { entries: [HILL], more: false });
    await press('Save it');
    expect(reason()).toMatch(/an earlier try had worked with other details/);
    expect(screen.queryByRole('button', { name: 'Save it' })).toBeNull();
    await press('Use Invented Hill Clinic, Nowra, NSW');
    expect(heading()).toBe('Old Practice');
  });

  it('lead back to the search when an earlier try had saved something else', async () => {
    await review();
    answers[ADD] = refused(409, 'form-used', { entries: [HILL], more: false });
    await press('Save it');
    await press('Back to the search');
    expect(heading()).toBe('Old Practices');
    await pass(300);
    await press("Add a practice that isn't listed");
    await press('Check before saving');
    answers[ADD] = () => Response.json(HARBOUR);
    await press('Save it');
    const [used, next] = bodies(ADD).map(({ form }) => form);
    expect(next).toEqual(expect.any(String));
    expect(next).not.toBe(used);
  });

  it('keep nothing for whoever signs in after somebody', async () => {
    await fillIn();
    answers['GET session'] = person('STAFF', 'lee@clinic.example');
    act(() => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await pass(0);
    expect(heading()).toBe('Old Practices');
    expect(valueOf(FIELD)).toBe('');
  });

  it.each([
    ['searching', SEARCH],
    ['checking', CHECK],
    ['saving', ADD],
  ])('lead to the sign-in when the session has ended while %s', async (_, what) => {
    await review();
    answers['GET session'] = signedOut;
    answers[what] = problem(404, 'not-found');
    if (what === ADD) {
      await press('Save it');
    } else {
      await press('Go back and correct it');
      if (what === CHECK) {
        await press('Check before saving');
      } else {
        await press('Back to the search');
        await pass(300);
      }
    }
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  describe('and the call that confirms an address', () => {
    const CALL_CHECK = `POST ${BASE}/entries/harbour/calls/check`;
    const RECORD = `POST ${BASE}/entries/harbour/calls`;
    const DECIDE = `POST ${BASE}/calls/call-1/decide`;
    const PAGE = 'Web page where you found this number';
    const GIVEN = 'Email address that they gave you';
    const ADDRESS = 'records@harbour.example';
    const CHECKED = { listing: 'https://harbour.example/contact', email: ADDRESS };
    const CONFIRMED = { ...HARBOUR, emailState: 'CONFIRMED', email: ADDRESS };
    const call = (more: object = {}) => ({
      id: 'call-1',
      oldPractice: HARBOUR,
      phone: '0255501234',
      ...CHECKED,
      calledBy: 'Bo Invented',
      calledAt: '2026-12-24T01:00:00Z',
      own: false,
      state: 'WAITING',
      endedAt: null,
      decidedBy: null,
      decidedBySuperAdmin: false,
      possibleDuplicate: false,
      ...more,
    });
    const YES = 'Yes, such a page shows (02) 5550 1234 for Harbour Medical in Nowra';
    const YES_NOW = 'Yes, confirm the address of Harbour Medical in Nowra';
    const NO = "No, or I'm not sure about Harbour Medical in Nowra";
    const NO_NOW = 'Drop the call to Harbour Medical in Nowra';
    const KEEP = 'Go back without deciding about Harbour Medical in Nowra';
    const waits = (more: object = {}) =>
      seen({ address: 'WAITS_FOR_SECOND_PERSON', call: call(more) });
    const isConfirmed = (more: object = {}) =>
      seen({
        address: 'CONFIRMED',
        oldPractice: CONFIRMED,
        call: call({ state: 'CONFIRMED', endedAt: '2026-12-24T01:00:00Z', ...more }),
      });
    const button = (name: string | RegExp) => screen.queryByRole('button', { name });

    async function openEntry() {
      answers[SEARCH] = found([HARBOUR]);
      await open('/old-practices');
      await search('harbour');
      await press('Harbour Medical, Nowra, NSW');
      await pass(0);
    }
    async function fillInCall() {
      await openEntry();
      await press('Confirm its email address');
      fireEvent.click(screen.getByRole('checkbox', { name: /^I called \(02\) 5550 1234/ }));
      type(PAGE, 'https://harbour.example/contact');
      type(GIVEN, ' Records@Harbour.example');
    }
    async function reviewCall() {
      await fillInCall();
      answers[CALL_CHECK] = () => Response.json(CHECKED);
      await press('Check before saving');
    }

    it('is not possible for one that was merged, and the other one is a press away', async () => {
      const staying = { ...HARBOUR, id: 'bay', name: 'Harbour Bay' };
      answers[ENTRY] = seen({
        address: 'MERGED',
        oldPractice: { ...HARBOUR, sameAs: 'bay' },
        staying,
      });
      await openEntry();
      expect(text()).toContain('is the same clinic as Harbour Bay, Nowra, NSW. Use that one.');
      expect(button('Confirm its email address')).toBeNull();
      expect(screen.queryByRole('link', { name: words.request.toThis })).toBeNull();
      answers[ENTRY.replace('harbour', 'bay')] = seen({ oldPractice: staying });
      await press('Open Harbour Bay, Nowra, NSW');
      await pass(0);
      expect(heading()).toBe('Old Practice');
      expect(text()).not.toContain('is the same clinic as');
      expect(button('Confirm its email address')).toBeTruthy();
      expect(screen.getByRole('link', { name: words.request.toThis })).toBeTruthy();
    });

    it('is not possible for one that was rejected', async () => {
      answers[ENTRY] = seen({ address: 'REJECTED', oldPractice: { ...HARBOUR, rejected: true } });
      await openEntry();
      expect(text()).toContain(words.call.REJECTED);
      expect(button('Confirm its email address')).toBeNull();
      expect(screen.queryByRole('link', { name: words.request.toThis })).toBeNull();
    });

    it('is recorded after a look at exactly what is saved', async () => {
      await reviewCall();
      expect(bodies(CALL_CHECK)).toEqual([
        {
          called: true,
          listing: 'https://harbour.example/contact',
          email: ' Records@Harbour.example',
        },
      ]);
      expect(heading()).toBe('Save this address?');
      expect(times(RECORD)).toBe(0);
      expect(text()).toContain(ADDRESS);
      expect(text()).toContain("You can't change it afterwards.");

      answers[RECORD] = unreachable;
      await press('Confirm this address');
      expect(reason()).toMatch(/may have been saved although no answer came/);
      answers[RECORD] = isConfirmed({ own: true });
      await press('Confirm this address');
      expect(heading()).toBe('Old Practice');
      expect(status()).toBe('The address is confirmed.');
      expect(text()).toContain('Email confirmed');
      expect(text()).toContain(ADDRESS);
      expect(text()).toContain('Call: You.');
      expect(button('Confirm its email address')).toBeNull();
      const [first, second] = bodies(RECORD);
      expect(second).toEqual(first);
      expect(first).toEqual({
        form: expect.any(String) as string,
        typedBy: EMAIL,
        details: { called: true, ...CHECKED },
      });
    });

    it('says everything that is missing together, and keeps what was typed', async () => {
      await fillInCall();
      answers[CALL_CHECK] = refused(422, 'entry-call-wrong', {
        wrong: ['CALL_MISSING', 'LISTING_WRONG', 'EMAIL_WRONG'],
      });
      await press('Check before saving');
      expect(text()).toContain('Call the number first, and then tick this.');
      expect(text()).toContain('It must start with https://.');
      expect(text()).toContain('This is not a complete email address.');
      expect(document.activeElement).toBe(screen.getByRole('checkbox'));
      expect(valueOf(GIVEN)).toBe(' Records@Harbour.example');

      answers[CALL_CHECK] = unreachable;
      await press('Check before saving');
      expect(reason()).toMatch(/Nothing was saved/);
      // Also after a look at the Old Practice.
      await press('Back to this Old Practice');
      await press('Confirm its email address');
      expect(valueOf(GIVEN)).toBe(' Records@Harbour.example');
      expect(screen.getByRole<HTMLInputElement>('checkbox').checked).toBe(true);

      answers[CALL_CHECK] = () => Response.json(CHECKED);
      await press('Check before saving');
      answers[RECORD] = refused(422, 'entry-call-wrong', { wrong: ['EMAIL_WRONG'] });
      await press('Confirm this address');
      expect(heading()).toBe('Confirm an email address');
      expect(status()).toBe('Nothing was saved. Correct what is marked below.');
      expect(valueOf(GIVEN)).toBe(' Records@Harbour.example');
    });

    it.each([
      ['practice-not-checked', 403, /FilesAcross must check your practice first/],
      ['practice-suspended', 403, /your practice is suspended/],
      ['product-off', 403, /has stopped new requests/],
      ['entry-doubtful', 409, /in the list twice/],
      ['entry-address-stopped', 409, /this isn't the address that was confirmed before/],
      ['entry-email-stopped', 409, /this email address can't be used\. Ask the Old Practice/],
      ['entry-change-waits', 409, /an address change is proposed/],
      ['temporarily-unavailable', 503, /it took too long/],
    ])('says why it is refused: %s', async (code, number, why) => {
      await reviewCall();
      answers[RECORD] = problem(number, code);
      await press('Confirm this address');
      expect(reason()).toMatch(why);
      expect(document.activeElement?.textContent).toBe(reason());
      await press('Go back and correct it');
      expect(valueOf(GIVEN)).toBe(' Records@Harbour.example');
      answers[CALL_CHECK] = problem(number, code);
      await press('Check before saving');
      expect(reason()).toMatch(why);
    });

    it('says when the next one is possible after too many', async () => {
      await reviewCall();
      answers[RECORD] = refused(429, 'entry-call-limit', { nextAt: '2026-12-25T01:00:00Z' });
      await press('Confirm this address');
      expect(reason()).toMatch(/^Nothing was saved, because your practice recorded too many calls/);
    });

    it('shows how it stands when an earlier try had worked with other details', async () => {
      await reviewCall();
      answers[RECORD] = unreachable;
      await press('Confirm this address');
      answers[RECORD] = problem(409, 'form-used');
      answers[ENTRY] = waits({ own: true });
      await press('Confirm this address');
      await pass(0);
      expect(heading()).toBe('Old Practice');
      expect(status()).toMatch(/an earlier try had worked with other details/);
      expect(text()).toContain('You called on');
      await press('Record another call');
      expect(valueOf(GIVEN)).toBe(' Records@Harbour.example');
      // It is another call, so somebody must say that they made it.
      expect(screen.getByRole<HTMLInputElement>('checkbox').checked).toBe(false);
      answers[CALL_CHECK] = () => Response.json(CHECKED);
      await press('Check before saving');
      answers[RECORD] = waits({ own: true });
      await press('Confirm this address');
      const forms = bodies(RECORD).map(({ form }) => form);
      expect(forms[1]).toBe(forms[0]);
      expect(forms[2]).not.toBe(forms[0]);
    });

    it('waits for somebody else when the caller added the number', async () => {
      answers[ENTRY] = seen({ needsSecond: true, typedEmail: 'rooms@harbour.example' });
      await openEntry();
      await press('Confirm its email address');
      expect(text()).toContain('You added this phone number yourself.');
      expect(text()).toContain('rooms@harbour.example');
      expect(valueOf(GIVEN)).toBe('');
      answers[CALL_CHECK] = () => Response.json(CHECKED);
      await press('Check before saving');
      answers[RECORD] = waits({ own: true });
      await press('Save it for a second person');
      expect(status()).toBe('The address is saved. It waits for a second person.');
      expect(text()).toContain(
        'Somebody else in your practice, or FilesAcross, must first look at',
      );
      expect(button(/^Yes/)).toBeNull();
      expect(button('Record another call')).not.toBeNull();
    });

    it.each([
      [true, YES, YES_NOW],
      [false, NO, NO_NOW],
    ])('is decided by a second person in two presses: %s', async (listed, answer, confirm) => {
      answers[ENTRY] = waits();
      await openEntry();
      expect(text()).toContain('Bo Invented called (02) 5550 1234 on');
      const page = screen.getByRole('link', { name: /^Open the web page/ });
      expect(page.getAttribute('href')).toBe('https://harbour.example/contact');
      expect(page.getAttribute('rel')).toBe('noopener noreferrer');

      await press(answer);
      expect(document.activeElement?.textContent).toMatch(/You can't undo this\.$/);
      expect(button('Record another call')).toBeNull();
      await press(KEEP);
      expect(document.activeElement).toBe(button(answer));
      expect(times(DECIDE)).toBe(0);

      await press(answer);
      answers[DECIDE] = unreachable;
      await press(confirm);
      expect(reason()).toMatch(/Try again/);
      answers[DECIDE] = listed
        ? isConfirmed({ decidedBy: 'Kim Invented' })
        : seen({ call: call({ state: 'NOT_LISTED', decidedBy: 'Kim Invented' }) });
      await press(confirm);
      expect(bodies(DECIDE)).toEqual([
        { listed, pressedBy: EMAIL },
        { listed, pressedBy: EMAIL },
      ]);
      expect(status()).toBe(
        listed
          ? 'The address is confirmed.'
          : "The call was dropped. It doesn't confirm the address.",
      );
      expect(text()).toContain(listed ? 'Web page looked at by: Kim' : 'Dropped by: Kim');
      expect(document.activeElement?.textContent).toBe('Old Practice');
    });

    it.each([
      ['second-person-needed', /you made this call yourself/],
      ['entry-call-decided', /this call was decided already/],
      ['entry-doubtful', /in the list twice/],
      ['entry-address-stopped', /this isn't the address that was confirmed before/],
      ['entry-email-stopped', /this email address can't be used\. Ask the Old Practice/],
      ['entry-change-waits', /an address change is proposed/],
    ])('shows how it stands when nothing can be decided: %s', async (code, why) => {
      answers[ENTRY] = waits();
      await openEntry();
      await press(YES);
      answers[DECIDE] = problem(409, code);
      answers[ENTRY] = isConfirmed();
      await press(YES_NOW);
      await pass(0);
      expect(status()).toMatch(why);
      expect(text()).toContain('Email confirmed');
      expect(times(ENTRY)).toBeGreaterThan(1);
    });

    it('keeps the question when the practice may not confirm now', async () => {
      answers[ENTRY] = waits();
      await openEntry();
      await press(YES);
      answers[DECIDE] = problem(403, 'practice-not-checked');
      await press(YES_NOW);
      expect(reason()).toMatch(/FilesAcross must check your practice first/);
      expect(button(KEEP)).not.toBeNull();
    });

    it('asks about the page of the caller, and shows the one of the entry too', async () => {
      answers[ENTRY] = waits({ listing: 'https://made-up.example/numbers' });
      await openEntry();
      expect(text()).toContain("this Old Practice's own website or a well-known public directory");
      expect(text()).toContain("If it is neither, or you aren't sure, the answer is no.");
      const links = screen.getAllByRole('link').map((one) => one.getAttribute('href'));
      expect(links).toContain('https://made-up.example/numbers');
      expect(
        screen
          .getByRole('link', { name: /^Web page given when this Old Practice was added/ })
          .getAttribute('href'),
      ).toBe(HARBOUR.listing);
    });

    it.each([
      [CONFIRMED, 'The address you were given is the confirmed one already.'],
      [{ ...CONFIRMED, email: 'desk@harbour.example' }, /has another confirmed address\.$/],
      [HARBOUR, /another call of your practice took its place\.$/],
    ])('says why an address is not used: %#', async (oldPractice, why) => {
      const overtaken = (more: object = {}) =>
        seen({
          oldPractice,
          address: oldPractice.emailState,
          call: call({ state: 'OVERTAKEN', oldPractice, ...more }),
        });
      await reviewCall();
      answers[RECORD] = overtaken({ own: true });
      await press('Confirm this address');
      expect(status()).toMatch(why);
      expect(text()).not.toContain('is confirmed.');
      expect(text().includes("isn't used")).toBe(why instanceof RegExp);

      answers[ENTRY] = waits();
      await press('Back to the search');
      await search('harbour');
      await press('Harbour Medical, Nowra, NSW');
      await pass(0);
      await press(YES);
      answers[DECIDE] = overtaken({ decidedBy: 'Kim Invented' });
      await press(YES_NOW);
      expect(status()).toMatch(why);
      expect(text().includes("isn't used")).toBe(why instanceof RegExp);
    });

    it.each([
      ['practice-suspended', /your practice is suspended/],
      ['product-off', /has stopped new requests/],
    ])('shows only why when nothing can be seen: %s', async (code, why) => {
      answers[ENTRY] = problem(403, code);
      answers[WAITING] = problem(403, code);
      await openEntry();
      expect(reason()).toMatch(why);
      expect(button('Try again')).toBeNull();
      expect(button('Confirm its email address')).toBeNull();
      await press('Back to the search');
      expect(text()).not.toContain('Waiting for a second person');
      expect(button('Try again')).toBeNull();
    });

    it('names the checks that are missing, and offers no call', async () => {
      answers[ENTRY] = seen({ missingChecks: ['ABN', 'CALL'] });
      await openEntry();
      expect(text()).toContain('Still missing: the ABN check, the call to your listed number.');
      expect(button('Confirm its email address')).toBeNull();
    });

    it('confirms an address again that was stopped, or proposes another one', async () => {
      const stopped = (more: object = {}) =>
        seen({ oldPractice: HARBOUR, address: 'STOPPED', ...more });
      answers[ENTRY] = stopped();
      await openEntry();
      expect(text()).toContain(words.call.stopped);
      expect(button('The address has changed')).not.toBeNull();
      await press('Confirm this address again');
      expect(heading()).toBe('Confirm an email address');
      cleanup();
      answers[ENTRY] = stopped({ missingChecks: ['ABN'] });
      await openEntry();
      expect(text()).toContain('Still missing: the ABN check.');
      expect(button('Confirm this address again')).toBeNull();
    });

    it('offers no call to one that may be in the list twice', async () => {
      answers[ENTRY] = seen({ address: 'POSSIBLE_DUPLICATE' });
      await openEntry();
      expect(text()).toContain('FilesAcross decides about that first.');
      expect(button('Confirm its email address')).toBeNull();
    });

    it('can only be dropped when the Old Practice may be in the list twice', async () => {
      const doubtful = { address: 'POSSIBLE_DUPLICATE' };
      answers[ENTRY] = seen({ ...doubtful, call: call({ possibleDuplicate: true }) });
      await openEntry();
      expect(text()).toContain('You can only drop this call.');
      expect(button(/^Yes/)).toBeNull();
      expect(button(/^Record another|^Confirm its/)).toBeNull();
      await press('Drop this call to Harbour Medical in Nowra');
      answers[DECIDE] = seen({
        ...doubtful,
        call: call({ possibleDuplicate: true, state: 'NOT_LISTED', decidedBy: 'Kim Invented' }),
      });
      await press(NO_NOW);
      expect(bodies(DECIDE)).toEqual([{ listed: false, pressedBy: EMAIL }]);
      expect(status()).toBe("The call was dropped. It doesn't confirm the address.");
      expect(text()).toContain('Dropped by: Kim Invented.');
    });

    it('is not needed when another practice made one, and nothing says who', async () => {
      answers[ENTRY] = seen({ address: 'CONFIRMED', oldPractice: CONFIRMED });
      await openEntry();
      expect(text()).toContain('Email confirmed');
      expect(text()).toContain(ADDRESS);
      expect(text()).not.toContain('Call:');
      expect(button('Confirm its email address')).toBeNull();
      expect(screen.getByRole('link', { name: 'Prepare a Request to this practice' })).toBeTruthy();
    });

    it('can be loaded again, and shows the details meanwhile', async () => {
      answers[ENTRY] = unreachable;
      await openEntry();
      expect(text()).toContain('Harbour Medical');
      expect(reason()).toMatch(/^We can't show what is known about its address/);
      answers[ENTRY] = seen();
      await press('Try again');
      await pass(0);
      expect(reason()).toBe('');
      expect(button('Confirm its email address')).not.toBeNull();
    });

    it('is listed under the search while it waits, and opens the Old Practice', async () => {
      answers[WAITING] = waitingCalls(
        [call(), call({ id: 'call-2', own: true, oldPractice: HILL })],
        true,
      );
      answers[ENTRY] = waits();
      await open('/old-practices');
      expect(text()).toContain('Waiting for a second person');
      expect(text()).toContain('Called by Bo Invented on');
      expect(text()).toContain('You made this call, so somebody else must decide.');
      // The list goes on, so that nobody's call stays out of reach.
      answers[`${WAITING}?before=call-2`] = unreachable;
      await press('Show more waiting calls');
      expect(reason()).toMatch(/^We can't show what waits for a second person/);
      answers[`${WAITING}?before=call-2`] = waitingCalls([
        call({
          id: 'call-3',
          oldPractice: { ...HILL, name: 'Invented Last' },
          possibleDuplicate: true,
        }),
      ]);
      await press('Show more waiting calls');
      expect(reason()).toBe('');
      expect(button('Invented Last, Nowra, NSW')).not.toBeNull();
      expect(text()).toContain('The call can only be dropped.');
      expect(button('Show more waiting calls')).toBeNull();
      await press('Harbour Medical, Nowra, NSW');
      await pass(0);
      expect(heading()).toBe('Old Practice');
      expect(
        screen.getByRole('heading', {
          level: 2,
          name: 'Does (02) 5550 1234 belong to Harbour Medical in Nowra?',
        }),
      ).toBeTruthy();
    });

    it('hides nothing silently when the waiting ones can not be loaded', async () => {
      answers[WAITING] = unreachable;
      await open('/old-practices');
      expect(reason()).toMatch(/^We can't show what waits for a second person/);
      answers[WAITING] = waitingCalls();
      await press('Try again');
      expect(reason()).toBe('');
      expect(text()).not.toContain('Waiting for a second person');
    });

    it.each(['the page', 'a call', 'a decision'])(
      'leads to the sign-in when somebody else signed in meanwhile: %s',
      async (what) => {
        const gone = problem(404, 'not-found');
        const leave = () => {
          answers['GET session'] = signedOut;
        };
        if (what === 'the page') {
          await open('/old-practices');
          answers[SEARCH] = found([HARBOUR]);
          await search('harbour');
          leave();
          answers[ENTRY] = gone;
          await press('Harbour Medical, Nowra, NSW');
        } else if (what === 'a call') {
          await reviewCall();
          leave();
          answers[RECORD] = gone;
          await press('Confirm this address');
        } else {
          answers[ENTRY] = waits();
          await openEntry();
          await press(NO);
          leave();
          answers[DECIDE] = gone;
          await press(NO_NOW);
        }
        await pass(0);
        expect(heading()).toBe('Sign in');
      },
    );

    /** The Super Admin chose that no practice confirms any more. */
    it('waits for FilesAcross when only FilesAcross confirms', async () => {
      answers[ENTRY] = seen({ onlyFilesAcross: true });
      await openEntry();
      await press('Confirm its email address');
      expect(text()).toContain('Only FilesAcross confirms addresses now.');
      fireEvent.click(screen.getByRole('checkbox', { name: /^I called/ }));
      type(PAGE, CHECKED.listing);
      type(GIVEN, ADDRESS);
      answers[CALL_CHECK] = () => Response.json(CHECKED);
      await press('Check before saving');
      expect(text()).toContain('After you save it, it waits for FilesAcross.');
      answers[RECORD] = seen({
        ...{ address: 'WAITS_FOR_SECOND_PERSON', onlyFilesAcross: true },
        call: call({ own: true }),
      });
      await press('Save it for FilesAcross');

      expect(status()).toBe('The address is saved. It waits for FilesAcross.');
      expect(text()).toContain('FilesAcross must look at the web page before the address is used.');
      expect(text()).not.toContain('Somebody else in your practice');
    });

    it('gives nobody in the practice a question that only FilesAcross answers', async () => {
      answers[ENTRY] = seen({
        ...{ address: 'WAITS_FOR_SECOND_PERSON', onlyFilesAcross: true },
        call: call(),
      });
      await openEntry();
      expect(button(YES)).toBeNull();
      expect(button(NO)).toBeNull();
    });

    it('says so when the choice was made meanwhile', async () => {
      answers[ENTRY] = waits();
      await openEntry();
      await press(YES);
      answers[DECIDE] = problem(409, 'only-filesacross-confirms');
      answers[ENTRY] = seen({
        ...{ address: 'WAITS_FOR_SECOND_PERSON', onlyFilesAcross: true },
        call: call(),
      });
      await press(YES_NOW);
      await pass(0);
      expect(status()).toContain('only FilesAcross confirms addresses now');
      expect(button(YES)).toBeNull();
    });

    describe('for the Super Admin', () => {
      const ALL_WAITING = 'GET directory/calls/waiting';
      const OTHERS = 'GET directory/calls';
      const DECIDE_ANY = 'POST directory/calls/practice-1/call-1/decide';
      const OWNER = 'owner@filesacross.example';
      const of = (one: object) => ({
        practice: 'practice-1',
        practiceName: 'Calling Clinic',
        call: one,
      });
      const done = call({ id: 'call-0', state: 'CONFIRMED', endedAt: '2026-12-24T02:00:00Z' });

      beforeEach(() => {
        answers['GET session'] = () =>
          Response.json({
            ...{ role: 'SUPER_ADMIN', state: 'SIGNED_IN', email: OWNER, ...MODE },
            ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
          });
        answers[ALL_WAITING] = waitingCalls([of(call())]);
        answers[OTHERS] = waitingCalls([of(done)], true);
        const noChanges = () => Response.json({ changes: [], more: false });
        answers['GET directory/changes/waiting'] = noChanges;
        answers['GET directory/changes/ended'] = noChanges;
      });

      it('shows which practice called, and older ones', async () => {
        await open('/');
        fireEvent.click(screen.getByRole('link', { name: 'Addresses of Old Practices' }));
        await pass(0);
        expect(heading()).toBe('Addresses of Old Practices');
        expect(text()).toContain('Calling Clinic');
        answers['GET directory/calls?before=call-0'] = unreachable;
        await press('Show older calls');
        expect(reason()).toMatch(/can't be shown/);
        answers['GET directory/calls?before=call-0'] = waitingCalls([
          of(
            call({
              id: 'call-9',
              state: 'NOT_LISTED',
              decidedBySuperAdmin: true,
              endedAt: '2026-12-01T02:00:00Z',
            }),
          ),
        ]);
        await press('Show older calls');
        expect(reason()).toBe('');
        expect(text()).toContain('Dropped without confirming the address');
        expect(text()).toContain('Confirmed');
        expect(button('Show older calls')).toBeNull();
      });

      it('can be the second person', async () => {
        await open('/old-practice-calls');
        await press(YES);
        answers[DECIDE_ANY] = problem(403, 'practice-suspended');
        await press(YES_NOW);
        expect(reason()).toMatch(/the practice that called is suspended/);
        answers[DECIDE_ANY] = () =>
          Response.json(call({ state: 'CONFIRMED', decidedBySuperAdmin: true }));
        answers[ALL_WAITING] = waitingCalls();
        await press(YES_NOW);
        await pass(0);
        expect(bodies(DECIDE_ANY)).toHaveLength(2);
        expect(bodies(DECIDE_ANY)[1]).toEqual({ listed: true, pressedBy: OWNER });
        expect(document.activeElement?.textContent).toBe('The address is confirmed.');
        expect(text()).toContain('Nothing is waiting.');
      });

      it.each([
        [CONFIRMED, 'the confirmed one already', 'Not needed, because this address was confirmed'],
        [
          { ...CONFIRMED, email: 'desk@harbour.example' },
          'has another confirmed address',
          'Not used, because this Old Practice has another confirmed address',
        ],
      ])('says why an address is not used: %#', async (oldPractice, why, listed) => {
        await open('/old-practice-calls');
        await press(YES);
        const overtaken = call({ state: 'OVERTAKEN', oldPractice, decidedBySuperAdmin: true });
        answers[DECIDE_ANY] = () => Response.json(overtaken);
        answers[ALL_WAITING] = waitingCalls();
        answers[OTHERS] = waitingCalls([of(overtaken)]);
        await press(YES_NOW);
        await pass(0);
        expect(document.activeElement?.textContent).toContain(why);
        expect(text()).toContain(listed);
      });

      it.each([
        ['entry-address-stopped', /this isn't the address that was confirmed before/],
        ['entry-email-stopped', /this email address can't be used/],
        ['entry-change-waits', /an address change is proposed.*That must be decided first/],
      ])('can only drop a call whose address was stopped: %s', async (code, why) => {
        await open('/old-practice-calls');
        await press(YES);
        answers[DECIDE_ANY] = problem(409, code);
        await press(YES_NOW);
        expect(reason()).toMatch(why);
        expect(reason()).toMatch(/ou can only drop the call\.$/);
      });

      it('says that a call is gone, and loads the list again', async () => {
        await open('/old-practice-calls');
        await press(YES);
        answers[DECIDE_ANY] = problem(404, 'not-found');
        answers[ALL_WAITING] = waitingCalls();
        await press(YES_NOW);
        await pass(0);
        expect(reason()).toBe(
          "This call isn't there any more, so nothing can be decided about it.",
        );
        expect(text()).toContain('Nothing is waiting.');
        expect(heading()).toBe('Addresses of Old Practices');
      });

      it('can only drop a call when the Old Practice may be in the list twice', async () => {
        await open('/old-practice-calls');
        await press(YES);
        // It was marked while the question was open.
        answers[DECIDE_ANY] = problem(409, 'entry-doubtful');
        answers[ALL_WAITING] = waitingCalls([of(call({ possibleDuplicate: true }))]);
        await press(YES_NOW);
        await pass(0);
        expect(reason()).toMatch(/may be in the list twice/);
        expect(button(/^Yes/)).toBeNull();
        expect(button('Drop this call to Harbour Medical in Nowra')).not.toBeNull();
      });

      it('shows more waiting ones, each with names of its own', async () => {
        answers[ALL_WAITING] = waitingCalls([of(call())], true);
        answers['GET directory/calls/waiting?before=call-1'] = waitingCalls([
          of(call({ id: 'call-2', oldPractice: HILL, phone: HILL.phone })),
        ]);
        await open('/old-practice-calls');
        await press('Show more waiting calls');
        expect(button('Show more waiting calls')).toBeNull();
        const names = [
          'Does (02) 5550 1234 belong to Harbour Medical in Nowra?',
          'Does (02) 5550 9876 belong to Invented Hill Clinic in Nowra?',
        ];
        expect(screen.getAllByRole('heading', { level: 3 }).map((one) => one.textContent)).toEqual(
          names,
        );
        const labels = screen.getAllByRole('button').map((one) => one.textContent);
        expect(new Set(labels).size).toBe(labels.length);
      });

      it('keeps the newer list when older ones come late', async () => {
        await open('/old-practice-calls');
        await press(NO);
        let reloaded: (answer: Response) => void = () => undefined;
        let older: (answer: Response) => void = () => undefined;
        answers[DECIDE_ANY] = () => Response.json(call({ state: 'NOT_LISTED' }));
        answers[OTHERS] = () =>
          new Promise((resolve) => {
            reloaded = resolve;
          });
        await press(NO_NOW);
        answers['GET directory/calls?before=call-0'] = () =>
          new Promise((resolve) => {
            older = resolve;
          });
        await press('Show older calls');
        const listed = (id: string, name: string) =>
          of(call({ id, state: 'NOT_LISTED', oldPractice: { ...HILL, name } }));
        reloaded(waitingCalls([listed('call-8', 'Invented Newer')], true)());
        await pass(0);
        older(waitingCalls([listed('call-9', 'Invented Older')])());
        await pass(0);
        expect(text()).toContain('Invented Newer');
        expect(text()).not.toContain('Invented Older');
        expect(button('Show older calls')).not.toBeNull();
      });

      it('says when it was decided meanwhile, and when nothing can be loaded', async () => {
        await open('/old-practice-calls');
        await press(NO);
        answers[DECIDE_ANY] = problem(409, 'entry-call-decided');
        answers[ALL_WAITING] = unreachable;
        await press(NO_NOW);
        await pass(0);
        expect(reason()).toMatch(/this call was decided already/);
        expect(reason()).toMatch(/The calls can't be shown/);
        answers[ALL_WAITING] = waitingCalls();
        await press('Try again');
        expect(text()).toContain('Nothing is waiting.');
      });

      it('is not there for anybody else', async () => {
        answers['GET session'] = person('PRACTICE_ADMIN', EMAIL);
        await open('/old-practice-calls');
        expect(heading()).toBe('Home');
        expect(screen.queryByRole('link', { name: 'Addresses of Old Practices' })).toBeNull();
      });
    });
  });
});

/** Story 8.1. What it shares with light and dark is tested there. */
describe('the palette', () => {
  const FAILED = /your choice of a palette may not be saved/;
  const PRACTICE = 'Same as my practice';
  interface Has {
    own?: string;
    version: number;
  }
  /** What the server has. */
  let stored: Has;
  let ofPractice: string | undefined;
  let email: string;

  /** As Palette.Stored decides it. */
  const paletteNow = () => {
    const startPalette = ofPractice ?? OURS;
    return { palette: stored.own ?? startPalette, ownPalette: stored.own ?? null, startPalette };
  };
  const answerNow = (endsInSeconds = 28_800) =>
    Response.json({
      ...{
        role: 'STAFF',
        state: 'SIGNED_IN',
        practice: '1',
        email,
        mode: 'SYSTEM',
        modeVersion: 0,
      },
      ...{ ...paletteNow(), paletteVersion: stored.version },
      ...{ endsInSeconds, warnInSeconds: Math.max(0, endsInSeconds - 600) },
    });
  /** As Palettes.choose decides it, for the last press that came. */
  const save = () => {
    const press = asked.findLast(({ what }) => what === 'POST palette')?.body;
    const {
      email: whose,
      palette,
      version,
    } = press as {
      email: string;
      palette?: string;
      version: number;
    };
    if (whose !== email || (version !== stored.version && palette !== stored.own)) {
      return problem(409, 'palette-changed')();
    }
    if (version === stored.version) {
      stored = { version: version + 1, ...(palette && { own: palette }) };
    }
    return Response.json({ ...paletteNow(), version: stored.version });
  };
  /** The page itself. Without a name it is Lavender. */
  const shown = () => document.documentElement.dataset.palette ?? 'lavender';
  const copy = () => /__Host-palette=([^;]*)/.exec(document.cookie)?.[1];
  const kept = () => copy()?.split('.')[0];
  /** As another tab, or an earlier page of this one, kept it. */
  const keep = (value: string) => {
    document.cookie = `__Host-palette=${value}; Path=/; Secure; SameSite=Strict`;
  };
  const FAR = '9999999999999';
  /** The channels of this page and of other tabs. Each one tells every other one, and not itself. */
  let channels: { name: string; onmessage?: (event: unknown) => void }[];
  class Channel {
    onmessage?: (event: unknown) => void;
    constructor(readonly name: string) {
      channels.push(this);
    }
    postMessage(data: unknown) {
      for (const one of channels) {
        if (one !== this && one.name === this.name) {
          one.onmessage?.({ data });
        }
      }
    }
    close() {
      channels = channels.filter((one) => one !== this);
    }
  }
  const group = () => within(screen.getByRole('group', { name: 'Palette' }));
  const chosen = () =>
    group().getByRole<HTMLInputElement>('radio', { checked: true }).labels?.[0]?.textContent;
  const choose = (name: string) => {
    fireEvent.click(group().getByRole('radio', { name }));
  };
  const saved = () =>
    asked
      .filter(({ what }) => what === 'POST palette')
      .map(({ body }) => (body as { palette?: string }).palette);
  /** An answer that comes when the test says so, about what the server had when it was asked. */
  function later(what: string, answer: Answer) {
    let give = (): void => undefined;
    answers[what] = () => {
      const now = answer();
      return new Promise<Response>((resolve) => {
        give = () => {
          resolve(now);
        };
      });
    };
    return async () => {
      give();
      await pass(0);
    };
  }
  /** What the browser tells every other tab. */
  const removedInAnotherTab = () => {
    act(() => {
      new Channel('palette').postMessage('removed');
    });
  };

  beforeEach(() => {
    stored = { version: 0 };
    ofPractice = undefined;
    email = 'robin@clinic.example';
    localStorage.clear();
    document.cookie = '__Host-palette=; Path=/; Secure; SameSite=Strict; Max-Age=0';
    channels = [];
    vi.stubGlobal('BroadcastChannel', Channel);
    delete document.documentElement.dataset.palette;
    answers['GET session'] = () => answerNow();
    answers['GET practices/1'] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    answers['POST palette'] = save;
  });

  /** NONE. */
  it('is Lavender for a new account, and the nine stand under two headings', async () => {
    await open('/appearance');
    expect(shown()).toBe('lavender');
    expect(chosen()).toBe(PRACTICE);
    expect(screen.getByText(/^This is Lavender now\./)).toBeTruthy();
    const names = (name: string) =>
      within(screen.getByRole('group', { name }))
        .getAllByRole<HTMLInputElement>('radio')
        .map((one) => one.labels?.[0]?.textContent);
    const standard = 'Clear blue, Clean white, Eucalyptus, Lavender, Sunset, Sea'.split(', ');
    const vivid = ['Lagoon', 'Mango', 'Flamingo'];
    expect(names('Standard')).toEqual(standard);
    expect(names('Vivid')).toEqual(vivid);
    expect(names('Palette')).toEqual([PRACTICE, ...standard, ...vivid]);
    expect(screen.queryByText('Look')).toBeNull();
  });

  /** CHOOSE. */
  it('shows at once, and is saved', async () => {
    const answer = later('POST palette', save);
    await open('/appearance');
    choose('Sea');
    expect(shown()).toBe('sea');
    await pass(0);
    expect(saved()).toEqual(['SEA']);
    await answer();
    expect(chosen()).toBe('Sea');
    expect(status()).toBe('');
    // Only the name, and until when it counts. Nothing about the person.
    expect(copy()).toMatch(/^sea\.\d+$/);
    expect(Object.keys(localStorage)).toEqual(['mode']);
    // The end of the session, in whole minutes.
    const end = Number(copy()?.split('.')[1]);
    expect(end % 60_000).toBe(0);
    const early = Date.now() + 28_800_000 - end;
    expect(early).toBeGreaterThanOrEqual(0);
    expect(early).toBeLessThan(60_000);
  });

  it('is kept without an age, for this address only', async () => {
    const written = vi.spyOn(document, 'cookie', 'set');
    try {
      stored = { own: 'SEA', version: 1 };
      await open('/');
      const [first = ''] = written.mock.calls.map(([text]) => text);
      expect(first).toMatch(/^__Host-palette=sea\.\d+; Path=\/; Secure; SameSite=Strict$/);
    } finally {
      written.mockRestore();
    }
  });

  /** PRACTICE and OWN. */
  it('is the one of the practice until somebody chooses, and again when they go back', async () => {
    ofPractice = 'SEA';
    await open('/appearance');
    expect(shown()).toBe('sea');
    expect(chosen()).toBe(PRACTICE);
    choose('Lavender');
    await pass(0);
    expect(stored).toEqual({ own: OURS, version: 1 });
    expect(shown()).toBe('lavender');
    expect(kept()).toBeUndefined();

    // The practice chooses another one. It is shown only to those who didn't choose.
    ofPractice = 'MANGO';
    await pass(3000);
    expect(shown()).toBe('lavender');
    expect(screen.getByText(/^This is Mango now\./)).toBeTruthy();
    const answer = later('POST palette', save);
    choose(PRACTICE);
    expect(shown()).toBe('mango');
    await pass(0);
    await answer();
    expect(saved()).toEqual([OURS, undefined]);
    expect(stored).toEqual({ version: 2 });
    expect(shown()).toBe('mango');
    ofPractice = 'SUNSET';
    await pass(3000);
    expect(shown()).toBe('sunset');
    expect(chosen()).toBe(PRACTICE);
  });

  it('has another name for the first choice of the Super Admin, who has no practice', async () => {
    answers['GET session'] = signedIn;
    await open('/appearance');
    expect(chosen()).toBe('The usual one');
    expect(screen.getByText('This is Lavender.')).toBeTruthy();
    expect(screen.queryByText(PRACTICE)).toBeNull();
  });

  /** OFFLINE. */
  it.each<[string, Answer]>([
    ['the server has a problem', problem(503, 'database-unavailable')],
    ['the server is unreachable', unreachable],
  ])('goes back to the stored one when %s, and says so', async (_, answer) => {
    stored = { own: 'SEA', version: 2 };
    await open('/appearance');
    answers['POST palette'] = answer;
    choose('Mango');
    await pass(0);
    expect(status()).toMatch(FAILED);
    expect(shown()).toBe('sea');
    expect(chosen()).toBe('Sea');
    expect(kept()).toBe('sea');
    answers['POST palette'] = save;
    choose('Mango');
    await pass(0);
    expect(status()).toBe('');
    expect(shown()).toBe('mango');
    answers['POST palette'] = answer;
    choose('Sea');
    await pass(0);
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    expect(status()).toBe('');
  });

  /** SHARED. */
  it('leaves nothing behind after signing out, and the sign-in page is Lavender', async () => {
    stored = { own: 'SEA', version: 1 };
    await open('/');
    expect([shown(), kept()]).toEqual(['sea', 'sea']);
    answers['DELETE session'] = nothing;
    answers['GET session'] = signedOut;
    await press('Sign out');
    expect(heading()).toBe('Sign in');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);

    // The next person never chose one.
    stored = { version: 0 };
    email = 'lee@clinic.example';
    answers['GET session'] = () => answerNow();
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(heading()).toBe('Home');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  it('leaves nothing behind when the session has ended before the page starts', async () => {
    // As firstPaint.js left it.
    document.documentElement.dataset.palette = 'sea';
    keep(`sea.${FAR}`);
    answers['GET session'] = signedOut;
    await open('/');
    expect(heading()).toBe('Sign in');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  it('is gone at the end of the session, also without the server', async () => {
    stored = { own: 'SEA', version: 1 };
    answers['GET session'] = () => answerNow(60);
    await open('/');
    expect(shown()).toBe('sea');
    answers['GET session'] = unreachable;
    await pass(61_000);
    expect(heading()).toBe('FilesAcross');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  it('of the next person replaces the one before in every tab', async () => {
    stored = { own: 'SEA', version: 5 };
    await open('/appearance');
    stored = { own: 'MANGO', version: 1 };
    email = 'lee@clinic.example';
    await pass(3000);
    expect([shown(), kept(), chosen()]).toEqual(['mango', 'mango', 'Mango']);
  });

  it('is not given to somebody else who signed in meanwhile', async () => {
    await open('/appearance');
    stored = { version: 0 };
    email = 'lee@clinic.example';
    choose('Sea');
    await pass(0);
    expect(stored).toEqual({ version: 0 });
    await pass(3000);
    expect([shown(), kept(), status()]).toEqual(['lavender', undefined, '']);
  });

  it('is not shown or kept by a late answer after signing out', async () => {
    const answer = later('POST palette', save);
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Colours' }));
    choose('Sea');
    await pass(0);
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    answers['DELETE session'] = nothing;
    answers['GET session'] = signedOut;
    await press('Sign out');
    await answer();
    expect(stored).toEqual({ own: 'SEA', version: 1 });
    expect(heading()).toBe('Sign in');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  it.each(['POST palette', 'GET session'])(
    'is not kept by a late answer after signing out in another tab: %s',
    async (what) => {
      stored = { own: 'SEA', version: 1 };
      await open('/appearance');
      expect(kept()).toBe('sea');
      const usual = answers['GET session'];
      const answer = later(what, what === 'GET session' ? () => answerNow() : save);
      if (what === 'GET session') {
        await pass(3000);
      } else {
        choose('Mango');
        await pass(0);
      }
      removedInAnotherTab();
      await answer();
      expect(kept()).toBeUndefined();

      // The same person is still signed in after all: the next answer says so.
      if (usual) answers['GET session'] = usual;
      await pass(3000);
      expect(kept()).toBe(what === 'GET session' ? 'sea' : 'mango');
    },
  );

  it('of the person in another tab stays while this one shows the sign-in page', async () => {
    answers['GET session'] = signedOut;
    await open('/');
    keep(`sea.${FAR}`);
    await pass(9000);
    expect(heading()).toBe('Sign in');
    expect(kept()).toBe('sea');
    expect(shown()).toBe('lavender');
  });

  it('does not go back because of an older answer that comes last', async () => {
    stored = { own: 'SEA', version: 1 };
    await open('/appearance');
    const older = later('GET session', () => answerNow());
    await pass(3000);
    // Another window chose, and a second question is quicker than the first one.
    stored = { own: 'MANGO', version: 2 };
    answers['GET session'] = () => answerNow();
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(shown()).toBe('mango');
    await older();
    expect([shown(), kept()]).toEqual(['mango', 'mango']);
  });

  /** The own version stays the same when the practice chooses, so it can't tell which is newer. */
  it('of the practice does not go back because of an older answer either', async () => {
    ofPractice = 'SEA';
    await open('/appearance');
    const older = later('GET session', () => answerNow());
    await pass(3000);
    ofPractice = 'MANGO';
    answers['GET session'] = () => answerNow();
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(shown()).toBe('mango');
    await older();
    expect([shown(), kept(), stored.version]).toEqual(['mango', 'mango', 0]);
  });

  it('of the practice shows at once to the Practice Admin who saved it', async () => {
    const admin = () => ({
      ...{ role: 'PRACTICE_ADMIN', state: 'SIGNED_IN', practice: '1', email },
      ...{ ...MODE, ...paletteNow(), paletteVersion: stored.version },
    });
    const settings = (version: number) => ({
      ...{ abn: '47999999901', name: 'Invented Clinic', missing: [], check: NOT_CHECKED },
      version,
    });
    answers['GET session'] = () =>
      Response.json({ ...admin(), endsInSeconds: 28_800, warnInSeconds: 28_200 });
    answers['GET practices/1/details'] = () => Response.json(settings(1));
    answers['GET practices/1/public-page'] = () => Response.json(NO_PUBLIC_PAGE);
    await open('/practice');
    expect(shown()).toBe('lavender');
    type("Colours of your team's screens", 'sea');
    answers['POST practices/1/details'] = () => {
      ofPractice = 'SEA';
      return Response.json({ ...settings(2), palette: 'SEA' });
    };
    // Without the three seconds until the next question.
    await press('Save the details');
    expect(heading()).toBe('Practice settings');
    expect([shown(), kept()]).toEqual(['sea', 'sea']);

    // Whoever has an own one keeps it.
    stored = { own: 'MANGO', version: 1 };
    await pass(3000);
    type("Colours of your team's screens", 'sunset');
    answers['POST practices/1/details'] = () => {
      ofPractice = 'SUNSET';
      return Response.json({ ...settings(3), palette: 'SUNSET' });
    };
    await press('Save the details');
    expect(shown()).toBe('mango');
  });

  /** A page that started with the copy, and never reached the server. */
  it('ends when the kept end says so, also when no answer ever came', async () => {
    document.documentElement.dataset.palette = 'sea';
    keep(`sea.${String(Date.now() + 60_000)}`);
    answers['GET session'] = unreachable;
    await open('/');
    await pass(58_000);
    expect(heading()).toBe('FilesAcross');
    expect([shown(), kept()]).toEqual(['sea', 'sea']);
    await pass(3000);
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  /** The kept end is up to a minute early, and must not count for somebody who is signed in. */
  it('stays after the kept end while the server says that the session goes on', async () => {
    stored = { own: 'SEA', version: 1 };
    keep(`sea.${String(Date.now() + 5000)}`);
    await open('/');
    await pass(20_000);
    expect([shown(), kept()]).toEqual(['sea', 'sea']);
  });

  it("is gone when the browser's Back button brings a page back, before any answer", async () => {
    stored = { own: 'SEA', version: 1 };
    await open('/');
    expect([shown(), kept()]).toEqual(['sea', 'sea']);
    answers['GET session'] = never;
    fireEvent(window, new PageTransitionEvent('pageshow', { persisted: true }));
    expect(heading()).toBe('FilesAcross');
    expect([shown(), kept()]).toEqual(['lavender', undefined]);
  });

  /** The answer on its way doesn't count any more, so somebody must ask again. */
  it('is asked for again when a page that is still checking is brought back', async () => {
    stored = { own: 'SEA', version: 1 };
    const older = later('GET session', () => answerNow());
    await open('/');
    fireEvent(window, new PageTransitionEvent('pageshow', { persisted: true }));
    answers['GET session'] = () => answerNow();
    await older();
    await pass(5000);
    expect(heading()).toBe('Home');
    expect([shown(), kept()]).toEqual(['sea', 'sea']);
  });

  /** Such a sign-in has no email address yet, and other versions than the person before. */
  it.each([true, false])(
    'and the mode are the ones of the next person who still misses a step, after a sign-out here: %s',
    async (here) => {
      const mode = () => document.documentElement.dataset.mode;
      const next = () =>
        Response.json({
          ...{ role: 'STAFF', state: 'SAVE_CODES', mode: 'DARK', modeVersion: 1 },
          ...{ palette: 'MANGO', ownPalette: 'MANGO', startPalette: OURS, paletteVersion: 1 },
          ...{ endsInSeconds: 600, warnInSeconds: 0 },
        });
      stored = { own: 'SEA', version: 7 };
      answers['GET session'] = () =>
        Response.json({
          ...{ role: 'STAFF', state: 'SIGNED_IN', practice: '1', email },
          ...{ mode: 'LIGHT', modeVersion: 7, ...paletteNow(), paletteVersion: 7 },
          ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
        });
      await open('/appearance');
      expect([shown(), mode()]).toEqual(['sea', 'light']);
      // The last press of the person before hangs.
      answers['POST palette'] = never;
      choose('Sunset');
      await pass(0);
      if (here) {
        fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
        answers['DELETE session'] = nothing;
        answers['GET session'] = signedOut;
        await press('Sign out');
        expect(shown()).toBe('lavender');
      }
      answers['GET session'] = next;
      fireEvent(document, new Event('visibilitychange'));
      await pass(0);
      expect(heading()).toBe('Save your recovery codes');
      expect([shown(), kept(), mode()]).toEqual(['mango', 'mango', 'dark']);
    },
  );

  it('leaves no older copy when the new one can not be kept', async () => {
    stored = { own: 'SEA', version: 1 };
    await open('/appearance');
    expect(kept()).toBe('sea');
    const real = Object.getOwnPropertyDescriptor(Document.prototype, 'cookie');
    // The browser says nothing when it refuses a cookie.
    const full = vi.spyOn(document, 'cookie', 'set').mockImplementation((text) => {
      if (text.includes('Max-Age=0')) {
        real?.set?.call(document, text);
      }
    });
    try {
      choose('Mango');
      await pass(0);
      expect(shown()).toBe('mango');
      expect(copy()).toBeUndefined();
    } finally {
      full.mockRestore();
    }
  });

  it('is there while the sign-in still misses a step', async () => {
    answers['GET session'] = () =>
      Response.json({
        ...{ role: 'STAFF', state: 'SAVE_CODES', ...MODE, palette: 'SEA', ownPalette: 'SEA' },
        ...{ endsInSeconds: 600, warnInSeconds: 0 },
      });
    await open('/');
    expect(shown()).toBe('sea');
  });

  it('is never on a page that sets up a sign-in', async () => {
    stored = { own: 'SEA', version: 1 };
    const page = await open('/');
    expect(shown()).toBe('sea');
    page.unmount();
    expect(shown()).toBe('lavender');
    // Also when the page before the app had let one through.
    document.documentElement.dataset.palette = 'sea';
    await open('/join');
    expect(shown()).toBe('lavender');
  });

  it('works without a place to keep it', async () => {
    const blocked = vi.spyOn(document, 'cookie', 'set').mockImplementation(() => undefined);
    try {
      await open('/appearance');
      choose('Sea');
      await pass(0);
      expect(shown()).toBe('sea');
      expect(status()).toBe('');
    } finally {
      blocked.mockRestore();
    }
  });
});

describe('a Request', () => {
  const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
  const PACK = '0190c1a0-0000-7000-8000-0000000000aa';
  const BASE = `practices/${PRACTICE}/signing-packs`;
  const PREPARE = `POST ${BASE}`;
  const FIND = `POST ${BASE}/${PACK}/open`;
  const CHANGE = `POST ${BASE}/${PACK}`;
  const APPOINTMENT = `POST ${BASE}/${PACK}/appointment`;
  const SEARCH = `POST practices/${PRACTICE}/directory/search`;
  const EMAIL = 'kim@clinic.example';
  const WHEN = 'Date of the appointment (optional)';
  const old = (id: string, name: string) => ({
    id,
    name,
    suburb: 'Nowra',
    state: 'NSW',
    phone: '0255501234',
    listing: 'https://listing.example/a',
    emailState: 'NOT_CONFIRMED',
  });
  const HARBOUR = old('harbour', 'Harbour Medical');
  const HILL = old('hill', 'Hill Clinic');
  const VALLEY = old('valley', 'Valley Rooms');
  const requestTo = (
    oldPractice: object,
    status = 'WAITING_FOR_SIGNATURE',
    reference = '7KQ-4TX',
  ) => ({
    id: `request ${reference}`,
    reference,
    status,
    oldPractice,
    // As the server says it of those that a corrected form can take the place of.
    ...(status === 'READY_TO_SEND' && {
      closing: {
        since: '2026-12-22T13:30:00Z',
        reopening: { to: 'READY_TO_SEND', day: '2027-06-20', othersWait: false },
      },
    }),
  });
  const SAVED = {
    id: PACK,
    version: 1,
    state: 'WAITING_FOR_SIGNATURE',
    name: 'Zoë Invented',
    dateOfBirth: '1961-04-03',
    email: 'zoe@patient.example',
    someoneElseSigns: false,
    canCheckPatient: false,
    notBelieved: false,
    waiting,
    missing: [],
    requests: [requestTo(HARBOUR)],
  };
  const EXISTING = {
    id: 'first',
    pack: 'other-pack',
    reference: '9CD-2FG',
    oldPractice: HARBOUR,
    preparedAt: '2026-12-01T01:00:00Z',
  };
  const saved =
    (more: object = {}) =>
    () =>
      Response.json({ ...SAVED, ...more });
  const refused = (status: number, code: string, more: object) => () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
  const conflict = (code: string, requests: object[] = []) => refused(409, code, { requests });
  const bodies = (what: string) =>
    asked.filter((one) => one.what === what).map((one) => one.body as Record<string, unknown>);
  const pageOf = (what: string) => bodies(what)[0]?.page;
  const text = () => document.body.textContent;
  const tick = (name: string) => screen.getByRole<HTMLInputElement>('checkbox', { name });

  async function choose(entry: ReturnType<typeof old>, first: boolean) {
    answers[SEARCH] = () =>
      Response.json({ entries: [entry], more: false, tooShort: false, tooLong: false });
    await press(first ? 'Choose an Old Practice' : 'Choose another Old Practice');
    expect(heading()).toBe('Old Practices');
    type('Name, suburb or phone number', entry.name);
    await pass(300);
    await press(`${entry.name}, Nowra, NSW`);
  }
  /** Everything that must be there. */
  async function fillIn() {
    await open('/prepare');
    type('Full name', 'Zoë Invented');
    type('Date of birth', '3/4/1961');
    type('Email address', 'zoe@patient.example');
    await choose(HARBOUR, true);
  }

  beforeEach(() => {
    answers['GET session'] = () =>
      Response.json({
        role: 'STAFF',
        state: 'SIGNED_IN',
        practice: PRACTICE,
        email: EMAIL,
        timeZone: 'Australia/Sydney',
        ...MODE,
        endsInSeconds: 28_800,
        warnInSeconds: 28_200,
      });
    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
  });

  it('starts on Home, and not for the Super Admin', async () => {
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Request records' }));
    await pass(0);
    expect(heading()).toBe('Prepare a Request');
    cleanup();
    answers['GET session'] = signedIn;
    await open('/prepare');
    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'Request records' })).toBeNull();
  });

  it('reminds of the rules for a patient under 18, and holds nothing up', async () => {
    const UNDER_18 = "This patient is under 18. Follow your clinic's rules about who can sign.";
    await fillIn();
    expect(text()).not.toContain('under 18');
    for (const [born, reminds] of [
      ['3/4/20', false],
      ['3/4/2015', true],
      ['3/4/1961', false],
      ['3/4/2030', false],
      ['3/4/2015', true],
    ] as const) {
      type('Date of birth', born);
      expect(text().includes(UNDER_18)).toBe(reminds);
    }
    fireEvent.click(tick('Someone else will sign'));
    expect(text()).not.toContain(UNDER_18);
    fireEvent.click(tick('Someone else will sign'));
    expect(text()).toContain(UNDER_18);
    answers[PREPARE] = saved({ dateOfBirth: '2015-04-03' });
    answers[FIND] = saved({ dateOfBirth: '2015-04-03' });
    await press('Prepare the Request');
    await pass(0);
    expect(heading()).toBe('Request details');
    expect(bodies(PREPARE)[0]?.details).toMatchObject({ someoneElseSigns: false });
    expect(text()).toContain(UNDER_18);
  });

  it('is prepared, and nothing typed is lost while an Old Practice is chosen', async () => {
    await fillIn();
    expect(heading()).toBe('Prepare a Request');
    expect(status()).toBe('Harbour Medical, Nowra, NSW is on the form.');
    expect(valueOf('Full name')).toBe('Zoë Invented');
    type('Previous name (optional)', 'Zoë Before');
    type(WHEN, '3/2/2027');
    fireEvent.click(tick('Someone else will sign'));
    await choose(HARBOUR, false);
    expect(status()).toBe('Harbour Medical, Nowra, NSW was chosen already.');
    await choose(HILL, false);
    await press('Choose another Old Practice');
    await press('Back to the Request');
    expect(status()).toBe('');
    expect(screen.getAllByRole('listitem')).toHaveLength(2);

    answers[PREPARE] = unreachable;
    await press('Prepare the Request');
    expect(reason()).toMatch(/may have been saved although no answer came/);
    answers[PREPARE] = saved();
    answers[FIND] = saved();
    await press('Prepare the Request');
    await pass(0);
    const [first, second] = bodies(PREPARE);
    expect(second).toEqual(first);
    expect(first).toEqual({
      form: expect.any(String) as string,
      typedBy: EMAIL,
      details: {
        name: 'Zoë Invented',
        dateOfBirth: '3/4/1961',
        previousName: 'Zoë Before',
        email: 'zoe@patient.example',
        phone: '',
        someoneElseSigns: true,
        appointment: '3/2/2027',
      },
      oldPractices: ['harbour', 'hill'],
      shown: [],
    });
    expect(heading()).toBe('Request details');
    expect(status()).toBe('The Request is prepared. Nothing was sent yet.');
    expect(text()).toContain('Reference: 7KQ-4TX');
    // Nothing about the Patient is in the address, the title or what the browser keeps.
    expect(window.location.pathname).toBe(`/prepare/${PACK}`);
    expect(JSON.stringify(window.history.state) + document.title).not.toMatch(/Zo|1961|patient\./);
    // It was a moment ago only once.
    cleanup();
    await open(`/prepare/${PACK}`, window.history.state);
    expect(valueOf('Full name')).toBe('Zoë Invented');
    expect(status()).toBe('');
  });

  it('begins with an Old Practice that was chosen before', async () => {
    answers[SEARCH] = () =>
      Response.json({ entries: [HILL], more: false, tooShort: false, tooLong: false });
    await open('/old-practices');
    type('Name, suburb or phone number', 'hill');
    await pass(300);
    await press('Hill Clinic, Nowra, NSW');
    fireEvent.click(screen.getByRole('link', { name: 'Prepare a Request to this practice' }));
    await pass(0);
    expect(heading()).toBe('Prepare a Request');
    expect(screen.getByRole('listitem').textContent).toContain('Hill Clinic');
    // Whoever opens this page next in the same tab begins with nothing.
    expect(JSON.stringify(window.history.state)).not.toContain('Hill');
    cleanup();
    await open('/prepare', window.history.state);
    expect(screen.queryByRole('listitem')).toBeNull();
  });

  it.each([
    [PRACTICE, EMAIL, 1],
    [PRACTICE, 'other@clinic.example', 0],
    ['another-practice', EMAIL, 0],
  ])('begins only with what the same person chose (%#)', async (practice, email, count) => {
    await open('/prepare', { usr: { oldPractice: { entry: HILL, practice, email } } });
    expect(heading()).toBe('Prepare a Request');
    expect(screen.queryAllByRole('listitem')).toHaveLength(count);
    expect(JSON.stringify(window.history.state)).not.toContain('Hill');
  });

  it('keeps what is on its way until the answer comes', async () => {
    await fillIn();
    let answer: (one: Response) => void = () => undefined;
    const late = () =>
      new Promise<Response>((resolve) => {
        answer = resolve;
      });
    const fieldIsLocked = () => screen.getByLabelText<HTMLInputElement>('Full name').readOnly;
    answers[PREPARE] = late;
    await press('Prepare the Request');
    expect(fieldIsLocked()).toBe(true);
    type('Full name', 'Zoë Later');
    fireEvent.click(tick('Someone else will sign'));
    await press('Remove Harbour Medical, Nowra, NSW');
    expect(valueOf('Full name')).toBe('Zoë Invented');
    expect(tick('Someone else will sign').checked).toBe(false);
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    answer(problem(503, 'temporarily-unavailable')());
    await pass(0);
    expect(fieldIsLocked()).toBe(false);
    type('Full name', 'Zoë Later');
    expect(valueOf('Full name')).toBe('Zoë Later');
    answers[PREPARE] = saved({ name: 'Zoë Later' });
    answers[FIND] = saved({ name: 'Zoë Later' });
    await press('Prepare the Request');
    await pass(0);

    answers[CHANGE] = late;
    type('Full name', 'Zoë Changed');
    await press('Save the changes');
    type('Full name', 'Zoë Too Early');
    expect(text()).not.toContain('The changes are saved.');
    answer(saved({ version: 2, name: 'Zoë Changed' })());
    await pass(0);
    expect(valueOf('Full name')).toBe('Zoë Changed');
    expect(text()).toContain('The changes are saved.');
    type('Full name', 'Zoë Again');
    expect(text()).not.toContain('The changes are saved.');
  });

  it('tells two Old Practices with the same name apart', async () => {
    const DUBBO = { ...HARBOUR, id: 'dubbo', suburb: 'Dubbo' };
    answers[FIND] = saved({
      requests: [requestTo(HARBOUR), requestTo(DUBBO, undefined, '222-222')],
    });
    await open(`/prepare/${PACK}`);
    await press('Remove Harbour Medical, Dubbo, NSW');
    const first = document.activeElement;
    expect(first?.textContent).toBe('Harbour Medical, Dubbo, NSW is removed from the form.');
    await press('Remove Harbour Medical, Nowra, NSW');
    const second = document.activeElement;
    expect(second?.textContent).toBe('Harbour Medical, Nowra, NSW is removed from the form.');
    // Another place, so that it is read aloud and gets the focus even with the same words.
    expect(second).not.toBe(first);
  });

  it('names no Old Practice again whose Record is there', async () => {
    answers[FIND] = saved({
      requests: [requestTo(HARBOUR, 'COMPLETE'), requestTo(HILL, undefined, '222-222')],
    });
    await open(`/prepare/${PACK}`);
    expect(text()).toContain('Harbour Medical, Nowra, NSW, 7KQ-4TX: ');
    expect(screen.queryByRole('button', { name: /^Remove Harbour/ })).toBeNull();
    await choose(HARBOUR, false);
    expect(status()).toBe('Harbour Medical, Nowra, NSW was chosen already.');
    answers[CHANGE] = saved({ version: 2 });
    await press('Save the changes');
    expect(bodies(CHANGE)[0]).toMatchObject({ oldPractices: ['hill'] });
  });

  it('says everything that must be corrected, and the first one has the focus', async () => {
    await open('/prepare');
    answers[PREPARE] = refused(422, 'request-wrong', {
      wrong: ['DATE_OF_BIRTH_WRONG', 'CONTACT_MISSING', 'OLD_PRACTICE_MISSING'],
      most: 10,
    });
    await press('Prepare the Request');
    expect(document.activeElement).toBe(screen.getByLabelText('Date of birth'));
    expect(text()).toContain('This is not a date of birth that can be right.');
    expect(text()).toContain('Fill in an email address or a phone number.');
    expect(text()).toContain('Choose at least one Old Practice.');
    // The others are still marked after one is corrected on another page.
    await choose(HARBOUR, true);
    expect(text()).not.toContain('Choose at least one Old Practice.');
    expect(text()).toContain('Fill in an email address or a phone number.');

    answers[PREPARE] = refused(422, 'request-wrong', {
      wrong: ['TOO_MANY_OLD_PRACTICES'],
      most: 4,
    });
    await press('Prepare the Request');
    expect(reason()).toContain('One form can name 4 Old Practices at most.');
  });

  it.each([
    ['DATE_OF_BIRTH_IN_FUTURE', 'Date of birth', 'This date of birth is in the future.'],
    [
      'APPOINTMENT_TOO_FAR',
      WHEN,
      'This date is more than 1 year ago or more than 5 years ahead. Correct it, or leave it out.',
    ],
  ])('says what is wrong with a date (%s)', async (wrong, label, words) => {
    await fillIn();
    answers[PREPARE] = refused(422, 'request-wrong', { wrong: [wrong], most: 0 });
    await press('Prepare the Request');
    expect(document.activeElement).toBe(screen.getByLabelText(label));
    expect(text()).toContain(words);
  });

  it('warns about an open one for the same patient, and can go on', async () => {
    await fillIn();
    answers[PREPARE] = conflict('request-exists', [EXISTING]);
    await press('Prepare the Request');
    expect(reason()).toMatch(/already has an open Request to the same Old Practice/);
    const link = screen.getByRole('link', {
      name: '9CD-2FG, Harbour Medical, prepared on 1 December 2026 (opens in a new tab)',
    });
    expect(link.getAttribute('href')).toBe('/requests/first');
    expect(link.getAttribute('target')).toBe('_blank');

    // About another patient, it means nothing.
    type('Full name', 'Zara Invented');
    expect(screen.queryByRole('link', { name: /9CD-2FG/ })).toBeNull();
    expect(reason()).toBe('');
    await press('Prepare the Request');
    type('Phone number', '0491 570 006');
    answers[PREPARE] = saved();
    answers[FIND] = saved();
    await press('Prepare it anyway');
    expect(bodies(PREPARE).map(({ shown }) => shown)).toEqual([[], [], ['first']]);
  });

  it('says when a chosen Old Practice is another one now, and replaces it when asked', async () => {
    await fillIn();
    await choose(HILL, false);
    const staying = old('bay', 'Harbour Bay Medical');
    answers[PREPARE] = refused(409, 'entry-merged', { requests: [], chosen: HARBOUR, staying });
    await press('Prepare the Request');
    expect(text()).toContain('Harbour Medical is the same clinic as Harbour Bay Medical');
    answers[PREPARE] = saved();
    answers[FIND] = saved();
    await press('Use Harbour Bay Medical, Nowra, NSW');
    expect(bodies(PREPARE)).toHaveLength(1);
    expect(screen.queryByRole('button', { name: /^Use Harbour Bay/ })).toBeNull();
    await press('Prepare the Request');
    expect(bodies(PREPARE)[1]?.oldPractices).toEqual(['bay', 'hill']);
  });

  it('says when a chosen Old Practice was not accepted', async () => {
    await fillIn();
    const chosen = { ...HARBOUR, rejected: true };
    answers[PREPARE] = refused(409, 'entry-rejected', { requests: [], chosen });
    await press('Prepare the Request');
    expect(text()).toContain(words.request.entry.notAccepted.replace('{{old}}', 'Harbour Medical'));
    expect(text()).toContain(words.request.entry.rejected);
    expect(valueOf('Full name')).toBe('Zoë Invented');
  });

  it('that an earlier try prepared is shown, and nothing typed is lost', async () => {
    await fillIn();
    answers[PREPARE] = conflict('form-used', [EXISTING]);
    await press('Prepare the Request');
    expect(reason()).toMatch(/an earlier try had worked with other details/);
    expect(screen.getByRole('link', { name: /^9CD-2FG/ })).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Prepare (the|it)/ })).toBeNull();
    expect(valueOf('Full name')).toBe('Zoë Invented');
    await press('Prepare another Request with what I typed');
    answers[PREPARE] = saved();
    answers[FIND] = saved();
    await press('Prepare the Request');
    const [first, second] = bodies(PREPARE);
    expect(second?.form).not.toBe(first?.form);
  });

  it('that an earlier try prepared can be sent again with another Old Practice', async () => {
    await fillIn();
    answers[PREPARE] = conflict('form-used', [EXISTING]);
    await press('Prepare the Request');
    await choose(HILL, false);
    answers[PREPARE] = saved();
    answers[FIND] = saved();
    await press('Prepare the Request');
    const [first, second] = bodies(PREPARE);
    expect(second?.form).not.toBe(first?.form);
    expect(second).toMatchObject({ oldPractices: ['harbour', 'hill'], shown: [] });
  });

  it.each([
    [problem(403, 'product-off'), /has stopped new requests/],
    [problem(403, 'practice-suspended'), /your practice is suspended/],
    [problem(503, 'temporarily-unavailable'), /Nothing was saved, because it took too long/],
    [
      refused(429, 'request-limit', { nextAt: '2026-12-25T01:00:00Z' }),
      /at 12:00\spm on 25 December 2026/,
    ],
  ])('says why it is not prepared (%#)', async (answer, said) => {
    await fillIn();
    answers[PREPARE] = answer;
    await press('Prepare the Request');
    expect(reason()).toMatch(said);
    expect(valueOf('Full name')).toBe('Zoë Invented');
  });

  it('that waits can change, with its Old Practices', async () => {
    answers[FIND] = saved({ requests: [requestTo(HARBOUR), requestTo(HILL, 'CLOSED', '222-222')] });
    await open(`/prepare/${PACK}`);
    expect(valueOf('Date of birth')).toBe('3/4/1961');
    expect(text()).not.toContain('Hill Clinic');
    await choose(VALLEY, false);
    await press('Remove Harbour Medical, Nowra, NSW');
    expect(document.activeElement?.textContent).toBe(
      'Harbour Medical, Nowra, NSW is removed from the form.',
    );
    answers[CHANGE] = saved({ version: 3, requests: [requestTo(VALLEY, undefined, '333-333')] });
    await press('Save the changes');
    expect(bodies(CHANGE)[0]).toMatchObject({ version: 1, oldPractices: ['valley'], shown: [] });
    expect(text()).toContain('The changes are saved.');
    expect(text()).toContain('Reference: 333-333');
    await press('Save the changes');
    expect(bodies(CHANGE)[1]).toMatchObject({ version: 3 });
  });

  it('that somebody else changed keeps the changes of both', async () => {
    answers[FIND] = saved();
    await open(`/prepare/${PACK}`);
    type('Full name', 'Zoë Mine');
    type('Previous name (optional)', 'Zoë Before');
    answers[CHANGE] = conflict('pack-changed');
    answers[FIND] = saved({
      version: 2,
      name: 'Zoë Theirs',
      phone: '0491570006',
      requests: [requestTo(HARBOUR), requestTo(HILL, undefined, '222-222')],
    });
    await press('Save the changes');
    expect(reason()).toMatch(/somebody else changed this Request meanwhile/);
    expect(reason()).toContain('Zoë Theirs');
    expect(valueOf('Full name')).toBe('Zoë Mine');
    expect(valueOf('Phone number')).toBe('0491 570 006');
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    answers[CHANGE] = saved({ version: 3 });
    await press('Save the changes');
    expect(bodies(CHANGE)[1]).toMatchObject({ version: 2, oldPractices: ['harbour', 'hill'] });
  });

  it('that was signed meanwhile offers a new one with what was typed', async () => {
    answers[FIND] = saved();
    await open(`/prepare/${PACK}`);
    type('Full name', 'Zoë Corrected');
    answers[CHANGE] = conflict('pack-signed');
    const SIGNED = { state: 'SIGNED', requests: [requestTo(HARBOUR, 'READY_TO_SEND')] };
    answers[FIND] = saved({ ...SIGNED, version: 2, phone: '0491570006' });
    await press('Save the changes');
    expect(status()).toMatch(/Your changes were not saved/);
    expect(text()).toContain('Ready to send');
    expect(screen.queryByLabelText('Full name')).toBeNull();
    // Once something is saved, nothing says any more that it wasn't.
    type(WHEN, '4/2/2027');
    answers[APPOINTMENT] = saved({ ...SIGNED, version: 3, appointment: '2027-02-04' });
    await press('Save the appointment');
    expect(text()).toContain('The changes are saved.');
    expect(status()).toBe('');
    await press('Prepare a corrected form');
    expect(heading()).toBe('Prepare a corrected form');
    expect(valueOf('Full name')).toBe('Zoë Corrected');
    // Somebody else had added it.
    expect(valueOf('Phone number')).toBe('0491 570 006');
    expect(valueOf(WHEN)).toBe('4/2/2027');
    expect(screen.getByRole('listitem').textContent).not.toContain('7KQ-4TX');
    answers[PREPARE] = conflict('request-exists', [EXISTING]);
    await press('Prepare the Request');
    expect(bodies(PREPARE)[0]).toMatchObject({ oldPractices: ['harbour'] });
  });

  it('of which one is signed on paper says what to do instead of correcting it', async () => {
    const requests = [requestTo(HARBOUR, 'WAITING_FOR_SIGNATURE')];
    answers[FIND] = saved({ state: 'SIGNED', requests });
    await open(`/prepare/${PACK}`);
    expect(text()).toContain("The form is signed, so these details can't change any more.");
    expect(text()).toContain('If something is wrong, prepare a new Request');
    expect(screen.queryByLabelText('Full name')).toBeNull();
    expect(
      screen.getByRole('button', { name: 'Prepare a new Request with these details' }),
    ).toBeTruthy();
  });

  it('that is signed can still get another appointment', async () => {
    const SIGNED = { state: 'SIGNED', requests: [requestTo(HARBOUR, 'SENT')] };
    answers[FIND] = saved({ ...SIGNED, appointment: '2027-02-03' });
    await open(`/prepare/${PACK}`);
    expect(text()).toContain('3 April 1961');
    expect(valueOf(WHEN)).toBe('3/2/2027');
    type(WHEN, 'soon');
    answers[APPOINTMENT] = refused(422, 'request-wrong', { wrong: ['APPOINTMENT_WRONG'], most: 0 });
    await press('Save the appointment');
    expect(document.activeElement).toBe(screen.getByLabelText(WHEN));
    type(WHEN, '4/2/2027');
    answers[APPOINTMENT] = conflict('pack-changed');
    answers[FIND] = saved({ ...SIGNED, version: 2, appointment: '2027-02-05' });
    await press('Save the appointment');
    expect(reason()).toContain('5/2/2027');
    expect(valueOf(WHEN)).toBe('4/2/2027');
    answers[APPOINTMENT] = saved({ ...SIGNED, version: 3, appointment: '2027-02-04' });
    await press('Save the appointment');
    expect(text()).toContain('The changes are saved.');
    expect(bodies(APPOINTMENT).at(-1)).toEqual({
      ...{ version: 2, typedBy: EMAIL, appointment: '4/2/2027' },
      page: pageOf(FIND),
    });
    expect(new Set(bodies(FIND).map(({ page }) => page)).size).toBe(1);
  });

  it('that has ended can only be prepared again', async () => {
    const closed = { ...requestTo(HILL, 'CLOSED', '222-222'), closedReason: 'EXPIRED' };
    answers[FIND] = saved({
      ...{ state: 'ENDED', canCheckPatient: true, patientCheck: undefined },
      requests: [requestTo(HARBOUR, 'COMPLETE'), closed],
    });
    await open(`/prepare/${PACK}`);
    expect(text()).toContain('Closed: the link for the Old Practice expired');
    expect(text()).toContain('This Request has ended');
    expect(screen.queryByLabelText(WHEN)).toBeNull();
    // Only the page of the Request says what a check is for now.
    expect(text()).not.toContain(words.patientCheck.field);
    await press('Prepare a new Request with these details');
    expect(valueOf('Full name')).toBe('Zoë Invented');
    expect(screen.getAllByRole('listitem').map((one) => one.textContent)).toEqual([
      expect.stringContaining('Harbour Medical') as string,
      expect.stringContaining('Hill Clinic') as string,
    ]);
  });

  it('that ended meanwhile says so when its appointment is refused', async () => {
    answers[FIND] = saved({ state: 'SIGNED', requests: [requestTo(HARBOUR, 'SENT')] });
    await open(`/prepare/${PACK}`);
    type(WHEN, '4/2/2027');
    answers[APPOINTMENT] = conflict('pack-ended');
    answers[FIND] = saved({ state: 'ENDED', requests: [requestTo(HARBOUR, 'COMPLETE')] });
    await press('Save the appointment');
    expect(screen.queryByLabelText(WHEN)).toBeNull();
    expect(reason()).not.toBe('');
    expect(document.activeElement?.textContent).toBe(reason());
  });

  it('that is not there, or not shown, says so', async () => {
    answers[FIND] = problem(404, 'not-found');
    await open(`/prepare/${PACK}`);
    expect(reason()).toBe("This Request wasn't found in your practice.");
    cleanup();
    answers[FIND] = problem(403, 'practice-suspended');
    await open(`/prepare/${PACK}`);
    expect(reason()).toMatch(/suspended/);
    cleanup();
    answers[FIND] = unreachable;
    await open(`/prepare/${PACK}`);
    expect(reason()).toMatch(/server didn't answer/);
    answers[FIND] = saved();
    await press('Try again');
    expect(valueOf('Full name')).toBe('Zoë Invented');
  });

  it('counts as one opening for as long as its form is there', async () => {
    answers[FIND] = saved({ requests: [requestTo(HARBOUR)] });
    await open(`/prepare/${PACK}`);
    answers[CHANGE] = saved({ version: 1 });
    await press('Save the changes');
    answers[CHANGE] = conflict('pack-changed');
    await press('Save the changes');
    const first = pageOf(FIND);
    expect(first).toMatch(/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/);
    expect(bodies(FIND).every(({ page, openedBy }) => page === first && openedBy === EMAIL)).toBe(
      true,
    );
    expect(bodies(CHANGE).map(({ page }) => page)).toEqual([first, first]);
    // Left, and opened again.
    fireEvent.click(screen.getByRole('link', { name: 'Back to Home' }));
    await pass(0);
    window.history.back();
    await act(() => vi.advanceTimersByTimeAsync(100));
    await pass(0);
    expect(heading()).toBe('Request details');
    expect(bodies(FIND).at(-1)?.page).not.toBe(first);
  });

  it('says when somebody opened too many to see it', async () => {
    const limit = refused(429, 'opening-limit', { nextAt: '2026-12-24T02:00:00Z' });
    const words = /you opened too many within 24 hours.* at 1:00\spm on 24 December 2026/;
    answers[FIND] = limit;
    await open(`/prepare/${PACK}`);
    expect(reason()).toMatch(words);
    cleanup();
    answers[FIND] = saved();
    await open(`/prepare/${PACK}`);
    answers[CHANGE] = limit;
    await press('Save the changes');
    expect(reason()).toMatch(words);
    cleanup();
    answers[FIND] = saved({ state: 'SIGNED', requests: [requestTo(HARBOUR, 'SENT')] });
    await open(`/prepare/${PACK}`);
    answers[APPOINTMENT] = limit;
    await press('Save the appointment');
    expect(reason()).toMatch(words);
  });

  it('that this page has no word for is shown all the same', async () => {
    const later = requestTo(HARBOUR, 'LATER');
    answers[FIND] = saved({
      state: 'SIGNED',
      requests: [later, { ...later, id: 'x', status: null }],
    });
    await open(`/prepare/${PACK}`);
    expect(screen.getAllByText('Another status')).toHaveLength(2);
  });

  it.each([
    ['opening', FIND],
    ['saving', CHANGE],
    ['saving the appointment', APPOINTMENT],
  ])('leads to the sign-in when the session has ended while %s', async (_, what) => {
    answers[FIND] = saved(
      what === APPOINTMENT ? { state: 'SIGNED', requests: [requestTo(HARBOUR, 'SENT')] } : {},
    );
    if (what === FIND) {
      answers[FIND] = unreachable;
    }
    await open(`/prepare/${PACK}`);
    answers[what] = problem(404, 'not-found');
    answers['GET session'] = signedOut;
    await press(
      what === FIND ? 'Try again' : what === CHANGE ? 'Save the changes' : 'Save the appointment',
    );
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  describe('whose patient was checked', () => {
    const check = (version: number, state = 'RECORDED') => ({
      patientCheck: { version, state, kind: 'MATCHED', at: '2026-12-23T13:30:00Z' },
    });

    it.each([
      [
        'another name',
        'Full name',
        'Zoë Other',
        { name: 'Zoë Other', ...check(2, 'DETAILS_CHANGED') },
      ],
      ['another phone', 'Phone number', '0491 570 006', { phone: '0491570006', ...check(1) }],
    ])('says before and after saving %s what becomes of it', async (_, label, value, now) => {
      answers[FIND] = saved(check(1));
      await open(`/prepare/${PACK}`);
      expect(text()).toContain(words.request.checkEnds);
      type(label, value);
      answers[CHANGE] = saved({ version: 2, ...now });
      await press('Save the changes');
      const hasEnded = label === 'Full name';
      expect(text()).toContain(hasEnded ? words.request.savedCheckEnded : words.request.saved);
      expect(text().includes('The check of the patient ended')).toBe(hasEnded);
      expect(text().includes(words.request.checkEnds)).toBe(!hasEnded);
      // It ended before this saving, so it isn't said again.
      type('Email address', 'other@patient.example');
      await press('Save the changes');
      expect(text()).not.toContain('The check of the patient ended');
    });

    it('says nothing of it when no check counts', async () => {
      answers[FIND] = saved(check(2, 'WITHDRAWN'));
      await open(`/prepare/${PACK}`);
      expect(text()).not.toContain(words.request.checkEnds);
    });
  });

  describe('for another Old Practice after one that refused', () => {
    beforeEach(() => {
      answers[FIND] = saved({
        state: 'SIGNED',
        requests: [requestTo(HARBOUR, 'REFUSED'), requestTo(HILL, 'SENT', '222-222')],
      });
    });

    it('begins with the details of the patient, and nobody is chosen', async () => {
      await open(`/prepare/${PACK}/another`);
      expect(heading()).toBe('Prepare a Request');
      expect(text()).toContain(words.request.anotherHelp);
      expect(valueOf('Full name')).toBe('Zoë Invented');
      expect(text()).not.toContain('Harbour Medical');
      expect(text()).not.toContain('Hill');
      expect(text()).not.toContain(words.correct.oldHeading);
      expect(screen.getByRole('button', { name: words.request.add })).toBeTruthy();
    });

    it('gets no form while the practice can start no new Requests', async () => {
      const session = answers['GET session'];
      answers['GET session'] = async () => {
        const now = await session?.();
        return Response.json({ ...((await now?.json()) as object), newRequestsStopped: true });
      };
      await open(`/prepare/${PACK}/another`);
      expect(text()).toContain(words.noNewRequests);
      expect(text()).not.toContain(words.request.anotherHelp);
      expect(screen.queryByRole('textbox')).toBeNull();
      expect(screen.queryByRole('button', { name: words.request.prepare })).toBeNull();
    });

    it('is not asked again by mistake with the same details either', async () => {
      await open(`/prepare/${PACK}`);
      await press(words.request.prepareSame);
      expect(text()).not.toContain('Harbour Medical');
      expect(text()).toContain('Hill');
    });
  });

  describe('that corrects one that is signed', () => {
    const CORRECTED = 'Prepare a corrected form';
    const READY = [
      requestTo(HARBOUR, 'READY_TO_SEND'),
      requestTo(HILL, 'READY_TO_SEND', '222-222'),
    ];
    const NEW = 'new-pack';
    const end = (reference: string) =>
      `POST practices/${PRACTICE}/requests/request%20${reference}/close`;
    const asPrepared = {
      id: NEW,
      name: 'Zoë Right',
      requests: [requestTo(HARBOUR, undefined, '333-333')],
    };
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;
    const CLOSE = 'Close 7KQ-4TX, Harbour Medical';

    async function prepare() {
      answers[FIND] = saved({ state: 'SIGNED', requests: READY });
      await open(`/prepare/${PACK}/corrected`);
      type('Full name', 'Zoë Right');
      answers[PREPARE] = saved(asPrepared);
      answers[`POST ${BASE}/${NEW}/open`] = saved(asPrepared);
      await press('Prepare the Request');
      await pass(0);
    }

    it('begins with its details, and says what is there already', async () => {
      answers[FIND] = saved({ state: 'SIGNED', requests: READY });
      await open(`/prepare/${PACK}/corrected`);
      expect(heading()).toBe(CORRECTED);
      expect(text()).toContain(words.correct.help);
      expect(valueOf('Full name')).toBe('Zoë Invented');
      expect(text()).not.toContain(words.correct.oldHeading);
      const mine = { ...EXISTING, id: 'request 7KQ-4TX', pack: PACK };
      answers[PREPARE] = conflict('request-exists', [mine]);
      await press('Prepare the Request');
      expect(reason()).toContain(words.correct.exists);
      expect(text()).toContain(words.correct.one);
      // Another one is a warning as always.
      answers[PREPARE] = conflict('request-exists', [mine, { ...EXISTING, id: 'second' }]);
      await press('Prepare it anyway');
      expect(reason()).toContain(words.request['request-exists']);
      expect(screen.getAllByText(words.correct.one)).toHaveLength(1);
    });

    it.each([
      ['WAITING_FOR_SIGNATURE', 'WAITING_FOR_SIGNATURE'],
      ['SIGNED', 'SENT'],
    ])('is not for one that is %s, %s', async (state, sent) => {
      answers[FIND] = saved({ state, requests: [requestTo(HARBOUR, sent)] });
      await open(`/prepare/${PACK}/corrected`);
      expect(heading()).toBe('Request details');
    });

    it('offers to close each old one, and closes none by itself', async () => {
      await prepare();
      expect(heading()).toBe('Request details');
      expect(text()).toContain(words.correct.oldHelp);
      expect(has('Close 222-222, Hill Clinic')).toBe(true);
      expect(asked.some(({ what }) => what.endsWith('/close'))).toBe(false);
      await press(CLOSE);
      expect(document.activeElement?.textContent).toContain(
        'You can open it again before 20 June 2027, without a new signature.',
      );
      await press('Keep it open');
      expect(document.activeElement?.textContent).toBe(CLOSE);
      expect(times(end('7KQ-4TX'))).toBe(0);
      await press(CLOSE);
      answers[end('7KQ-4TX')] = nothing;
      await press('Close this old Request');
      expect(bodies(end('7KQ-4TX'))).toEqual([
        {
          ...{ status: 'READY_TO_SEND', since: '2026-12-22T13:30:00Z', telling: 'NOBODY' },
          ...{ pressedBy: EMAIL, choice: 'WRONG_DETAILS' },
        },
      ]);
      expect(document.activeElement?.textContent).toBe('7KQ-4TX is closed.');
      expect(has(CLOSE)).toBe(false);
      expect(has('Close 222-222, Hill Clinic')).toBe(true);
    });

    it('is only for what was not sent, and offers only that for closing', async () => {
      const SENT = requestTo(HILL, 'SENT', '222-222');
      answers[FIND] = saved({
        state: 'SIGNED',
        requests: [READY[0], SENT, requestTo(VALLEY, 'CLOSED', '444-444')],
      });
      await open(`/prepare/${PACK}/corrected`);
      expect(has('Remove Harbour Medical, Nowra, NSW')).toBe(true);
      expect(text()).not.toMatch(/Hill Clinic|Valley Rooms/);
      // One that was sent isn't what they correct, although it has the same signature.
      await choose(HILL, false);
      const existing = [READY[0], SENT].map((one) => ({ ...EXISTING, ...one, pack: PACK }));
      answers[PREPARE] = conflict('request-exists', existing);
      await press('Prepare the Request');
      expect(reason()).toContain(words.request['request-exists']);
      expect(reason()).not.toContain(words.correct.exists);
      expect(screen.getAllByText(words.correct.one)).toHaveLength(1);
      answers[PREPARE] = saved(asPrepared);
      answers[`POST ${BASE}/${NEW}/open`] = saved(asPrepared);
      await press('Prepare it anyway');
      await pass(0);
      expect(has(CLOSE)).toBe(true);
      expect(screen.getAllByRole('button', { name: /^Close / })).toHaveLength(1);
    });

    it('that is corrected again offers the old ones of both', async () => {
      await prepare();
      await press('Close 222-222, Hill Clinic');
      answers[end('222-222')] = nothing;
      await press('Close this old Request');
      const change = `POST ${BASE}/${NEW}`;
      type('Full name', 'Zoë Third');
      answers[change] = conflict('pack-signed');
      answers[`POST ${BASE}/${NEW}/open`] = saved({
        ...{ id: NEW, version: 2, state: 'SIGNED', name: 'Zoë Right' },
        requests: [requestTo(HARBOUR, 'READY_TO_SEND', '333-333')],
      });
      await press('Save the changes');
      expect(has(CLOSE)).toBe(true);
      await press(CORRECTED);
      expect(valueOf('Full name')).toBe('Zoë Third');
      const third = { id: 'third-pack', name: 'Zoë Third' };
      answers[PREPARE] = saved(third);
      answers[`POST ${BASE}/third-pack/open`] = saved(third);
      await press('Prepare the Request');
      await pass(0);
      expect(
        screen.getAllByRole('button', { name: /^Close / }).map((one) => one.textContent),
      ).toEqual([CLOSE, 'Close 333-333, Harbour Medical']);
    });

    it('offers the old ones also when a lost try had prepared it with other details', async () => {
      answers[FIND] = saved({ state: 'SIGNED', requests: READY });
      await open(`/prepare/${PACK}/corrected`);
      answers[PREPARE] = unreachable;
      await press('Prepare the Request');
      expect(has(CLOSE)).toBe(false);
      type('Full name', 'Zoë Right');
      answers[PREPARE] = conflict('form-used', [EXISTING]);
      await press('Prepare the Request');
      expect(reason()).toContain(words.request['form-used']);
      expect(text()).toContain(words.correct.oldHelp);
      expect(has('Close 222-222, Hill Clinic')).toBe(true);
      await press(CLOSE);
      answers[end('7KQ-4TX')] = nothing;
      await press('Close this old Request');
      expect(document.activeElement?.textContent).toBe('7KQ-4TX is closed.');
      expect(has(CLOSE)).toBe(false);
      // Whoever goes on from here has only the other one left.
      await press(words.request.another);
      answers[PREPARE] = saved(asPrepared);
      answers[`POST ${BASE}/${NEW}/open`] = saved(asPrepared);
      await press('Prepare the Request');
      await pass(0);
      expect(has(CLOSE)).toBe(false);
      expect(has('Close 222-222, Hill Clinic')).toBe(true);
    });

    it.each<[string, Answer, string, boolean]>([
      ['nothing answers', unreachable, words.stop.refused.failed, true],
      ['it was sent', problem(409, 'request-changed'), words.correct.changed, false],
      [
        'its records arrived',
        problem(409, 'request-received'),
        words.stop.refused['request-received'],
        false,
      ],
      ['it had ended', problem(409, 'request-ended'), words.stop.refused['request-ended'], false],
    ])('says that an old one is not closed when %s', async (_, answer, said, stays) => {
      await prepare();
      await press(CLOSE);
      answers[end('7KQ-4TX')] = answer;
      await press('Close this old Request');
      expect(reason()).toContain(said);
      expect(text()).not.toContain('7KQ-4TX is closed.');
      expect(has('Close this old Request')).toBe(stays);
    });

    it('leads to an old one that was sent meanwhile, and never closes it from here', async () => {
      await prepare();
      await press(CLOSE);
      answers[end('7KQ-4TX')] = problem(409, 'request-changed');
      await press('Close this old Request');
      expect(has(CLOSE)).toBe(false);
      expect(text()).toContain(words.correct.sent);
      const link = screen.getByRole('link', { name: /^7KQ-4TX, Harbour Medical/ });
      expect(link.getAttribute('href')).toMatch(/^\/requests\//);
      // The other one still can be closed here.
      expect(has('Close 222-222, Hill Clinic')).toBe(true);
    });

    it('leads to the sign-in when the session has ended while an old one is closed', async () => {
      await prepare();
      await press(CLOSE);
      answers[end('7KQ-4TX')] = problem(401, 'not-signed-in');
      answers['GET session'] = signedOut;
      await press('Close this old Request');
      expect(heading()).toBe('Sign in');
    });
  });
});

describe('the Requests', () => {
  const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
  const EMAIL = 'kim@clinic.example';
  const LIST = `POST practices/${PRACTICE}/requests/list`;
  const OPEN = `POST practices/${PRACTICE}/requests/one/open`;
  const EARLIER = `POST practices/${PRACTICE}/requests/one/history`;
  const VIEWED = `GET practices/${PRACTICE}/requests/one/viewed-by`;
  const row = (id: string, more: object = {}) => ({
    id,
    reference: '7KQ-4TX',
    patient: `Zoë ${id}`,
    oldPractice: { name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
    status: 'SENT',
    since: '2026-12-20T13:30:00Z',
    days: 4,
    ...more,
  });
  const NEXT = { day: '2026-12-24', since: '2026-12-20T13:30:00Z', id: 'b' };
  const list =
    (requests: object[], next: object | null = null) =>
    () =>
      Response.json({ requests, next });
  const entry = (id: string, more: object = {}) => ({
    ...{ id, at: '2026-12-23T13:30:00Z', actor: 'PERSON', name: 'Kim Invented', changed: [] },
    // As the server sends what isn't there.
    ...{ event: null, from: null, to: null, closedReason: null, device: null },
    ...more,
  });
  const ONE = {
    ...row('one', { patient: 'Zoë Invented', appointment: '2027-02-03' }),
    pack: 'pack-of-one',
    packVersion: 1,
    answers: [],
    canCheckPatient: false,
    notBelieved: false,
    waiting,
    missing: [],
    sentOthers: [],
    filesDeleted: false,
    perhapsWrong: [],
    askedFiles: [],
    rounds: [],
    ended: [],
    refusedToo: [],
    oldPractice: {
      ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
      ...{ phone: '0255501234', listing: 'https://a.example/', emailState: 'NOT_CONFIRMED' },
    },
    dateOfBirth: '1961-04-03',
    phone: '0491570006',
    someoneElseSigns: true,
    history: [entry('newest', { event: 'SIGNING_PACK_PREPARED' })],
    moreHistory: false,
    notes: [],
    moreNotes: false,
  };
  /** What the question about its end says. */
  const stoppable = (others: number, keptDays = 30, more: object = {}) => ({
    ...{ others, keptDays, canWithdraw: true, telling: 'EMAIL' },
    reopening: { to: 'READY_TO_SEND', day: '2027-06-20', othersWait: false },
    ...more,
  });
  const SIGNED_FORM = {
    ...{ at: '2026-12-23T13:30:00Z', method: 'DRAWN', device: 'TABLET' },
    ...{ helper: null, signer: null, check: null, canCheck: false },
  };
  /** As the server says it of each one that is ready to be sent. */
  const sendingOf = (shown: { status?: string; missing: string[] }) =>
    shown.status === 'READY_TO_SEND' && {
      sending: {
        ...{ version: 0, address: 'records@harbour.example', urgent: false },
        ...{ missing: shown.missing, others: [] },
      },
    };
  const one =
    (more: object = {}) =>
    () =>
      Response.json({ ...sendingOf({ ...ONE, ...more }), ...ONE, ...more });
  const as =
    (role: string, email = EMAIL) =>
    () =>
      Response.json({
        ...{ role, state: 'SIGNED_IN', practice: PRACTICE, email, timeZone: 'Australia/Sydney' },
        ...{ ...MODE, endsInSeconds: 28_800, warnInSeconds: 28_200 },
      });
  const text = () => document.body.textContent;
  const rows = () => screen.getAllByRole('listitem').map((item) => item.textContent);
  /** Every page of a Request has one for a note. */
  const otherBoxes = () =>
    screen.queryAllByRole('textbox').filter((one) => one !== screen.queryByLabelText('New note'));
  const bodies = (what: string) =>
    asked.filter((found) => found.what === what).map((found) => found.body as { page: string });
  /** React asks twice in tests, and the same page then gives the same ID. */
  const pages = () => new Set(bodies(OPEN).map(({ page }) => page));
  async function follow(name: string) {
    fireEvent.click(screen.getByRole('link', { name }));
    await pass(0);
  }

  beforeEach(() => {
    forgetOpenedPage();
    answers['GET session'] = as('STAFF');
    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({ name: 'Invented Clinic', check: NOT_CHECKED });
    answers[LIST] = list([row('a'), row('b')]);
    answers[OPEN] = one();
  });

  it('are listed with every fact, from Home', async () => {
    answers[LIST] = list([
      row('a', { days: 0, appointment: '2027-02-03' }),
      row('b', { days: 1, status: 'CANNOT_UPLOAD' }),
      row('c'),
    ]);
    await open('/');
    await follow('All requests');
    expect(heading()).toBe('All requests');
    const [first, second, third] = rows();
    for (const fact of ['Zoë a', 'Harbour Medical, Nowra, NSW', 'Sent', 'Since today']) {
      expect(first).toContain(fact);
    }
    expect(first).toContain('3 February 2027');
    expect(first).toContain('7KQ-4TX');
    expect(second).toContain("Can't upload");
    expect(second).toMatch(/1 day(?!s)/);
    expect(second).not.toContain('Appointment');
    expect(third).toContain('4 days');
    expect(bodies(LIST)[0]).toEqual({ list: 'OPEN' });
    await follow('Zoë a');
    expect(window.location.pathname).toBe('/requests/a');
  });

  it('that have finished are in another list', async () => {
    await open('/requests');
    answers[LIST] = list([
      row('c', { status: 'CLOSED', closedReason: 'WITHDRAWN' }),
      row('d', { status: 'COMPLETE' }),
    ]);
    await follow('Finished requests');
    expect(heading()).toBe('Finished requests');
    expect(bodies(LIST).at(-1)).toEqual({ list: 'FINISHED' });
    const [closed, complete] = rows();
    expect(closed).toContain('Closed: the permission was withdrawn');
    // In Sydney it was the next day already.
    expect(closed).toContain('21 December 2026');
    expect(complete).toContain('Complete');
    expect(text()).not.toContain('4 days');
    answers[LIST] = list([row('a')]);
    await follow('All requests');
    expect(rows()).toHaveLength(1);
  });

  it('explain how to start when there are none', async () => {
    answers[LIST] = list([]);
    await open('/requests');
    expect(text()).toContain('There is no open Request. To start one, choose "Request records"');
    expect(screen.queryByRole('list')).toBeNull();
    await follow('Request records');
    expect(heading()).toBe('Prepare a Request');
    await follow('All requests');
    await follow('Finished requests');
    expect(text()).toContain('No Request has finished yet.');
  });

  it('come in parts, and nobody is there twice', async () => {
    answers[LIST] = list([row('a'), row('b')], NEXT);
    await open('/requests');
    answers[LIST] = unreachable;
    await press('Show more Requests');
    expect(reason()).toMatch(/server didn't answer/);
    expect(rows()).toHaveLength(2);
    answers[LIST] = list([row('b', { status: 'OPENED' }), row('c')]);
    await press('Try again');
    expect(bodies(LIST).at(-1)).toEqual({ list: 'OPEN', after: NEXT });
    expect(rows()).toHaveLength(3);
    expect(rows()[1]).toContain('Opened');
    expect(document.activeElement?.textContent).toBe('Zoë c');
    expect(reason()).toBe('');
    expect(screen.queryByRole('button', { name: 'Show more Requests' })).toBeNull();
  });

  it('are asked for only once at a time', async () => {
    answers[LIST] = list([row('a')], NEXT);
    await open('/requests');
    const before = times(LIST);
    answers[LIST] = never;
    await press('Show more Requests');
    await press('Show more Requests');
    expect(times(LIST)).toBe(before + 1);
  });

  it.each<[string, Answer, RegExp]>([
    ['the server is unreachable', unreachable, /server didn't answer/],
    ['the practice is suspended', problem(403, 'practice-suspended'), /suspended/],
  ])('say why they are not shown: %s', async (_, answer, words) => {
    answers[LIST] = answer;
    await open('/requests');
    expect(reason()).toMatch(words);
    expect(text()).not.toContain('There is no open Request');
    answers[OPEN] = answer;
    await open('/requests/one');
    expect(reason()).toMatch(words);
  });

  it('are not for the Super Admin', async () => {
    answers['GET session'] = signedIn;
    for (const address of ['/requests', '/requests/finished', '/requests/one']) {
      await open(address);
      expect(heading()).toBe('Home');
      expect(screen.queryByRole('link', { name: 'All requests' })).toBeNull();
      cleanup();
    }
  });

  it('show everything about one, and nothing of it in the address or the title', async () => {
    answers[OPEN] = one({ previousName: 'Zoë Before', email: 'zoe@patient.example' });
    await open('/requests/one');
    expect(heading()).toBe('Request');
    for (const fact of [
      ...['Zoë Invented', '3 April 1961', 'Zoë Before', 'zoe@patient.example', '0491 570 006'],
      ...['Harbour Medical, Nowra, NSW', '(02) 5550 1234', '7KQ-4TX', 'Sent', '4 days'],
      '3 February 2027',
    ]) {
      expect(text()).toContain(fact);
    }
    expect(bodies(OPEN)[0]).toEqual({ page: expect.any(String) as string, openedBy: EMAIL });
    expect(document.title).toBe('Request - FilesAcross');
    expect(
      window.location.href + JSON.stringify(window.history.state) + JSON.stringify(sessionStorage),
    ).not.toMatch(/Zo|1961|patient\./);
    expect(
      screen.getByRole('link', { name: 'Open the form of this Request' }).getAttribute('href'),
    ).toBe('/prepare/pack-of-one');
  });

  it('that has finished says when it ended, and not that it waits', async () => {
    answers[OPEN] = one({ status: 'CLOSED', closedReason: 'NOT_SIGNED' });
    await open('/requests/one');
    expect(text()).toContain('Closed: not signed in time');
    expect(text()).toContain('21 December 2026');
    expect(text()).not.toContain('Waiting');
  });

  it('say how many files came and what they were called, and never which', async () => {
    const event = 'RECORDS_SENT';
    answers[OPEN] = one({
      history: [
        entry('1', { event, files: 1, sentAs: 'FULL' }),
        entry('2', { event, files: 12, sentAs: 'FULL' }),
        entry('3', { event, files: 1, sentAs: 'SUMMARY' }),
        entry('4', { event, files: 3, sentAs: 'SUMMARY' }),
        // A later server knows another kind.
        entry('5', { event, files: 3, sentAs: 'LATER' }),
        entry('6', { event }),
      ],
    });
    await open('/requests/one');
    expect(
      ['1', '2', '3', '4', '5', '6'].map(
        (id) => document.getElementById(id)?.querySelector('p')?.textContent,
      ),
    ).toEqual([
      'The Old Practice sent 1 file and called it the full record.',
      'The Old Practice sent 12 files and called them the full record.',
      'The Old Practice sent 1 file and called it a summary.',
      'The Old Practice sent 3 files and called them a summary.',
      'The Old Practice sent files.',
      'The Old Practice sent files.',
    ]);
  });

  it('say what became of files that were sent, by number and reason, and never which', async () => {
    const more = {
      a: { event: 'FILES_REFUSED', files: 2, refused: 'PASSWORD' },
      // A later server knows another reason.
      b: { event: 'FILES_REFUSED', files: 1, refused: 'LATER' },
      c: { event: 'FILES_REFUSED' },
      c1: { event: 'FILES_REFUSED', files: 1, refused: 'OTHER_PERSON' },
      c2: { event: 'FILES_REFUSED', files: 2, refused: 'SEVERAL_PEOPLE' },
      d: { event: 'FILES_LEFT_OUT', files: 1 },
      e: { event: 'FILES_LEFT_OUT', files: 2 },
      f: { event: 'FILES_TAKEN_BACK' },
      g: { event: 'FILES_RETURNED', files: 2, returned: 'ALL_REFUSED' },
      h: { event: 'FILES_RETURNED', files: 1, returned: 'NO_ANSWER' },
      i: { event: 'FILES_RETURNED', files: 3, returned: 'NOT_CHECKED' },
      j: { event: 'FILES_RETURNED', files: 3, returned: 'LATER' },
      k: { event: 'CHECK_DELAYED' },
      l: { event: 'FILES_CONFIRMED', files: 1, saidBy: 'Rita Receptionist' },
      m: { event: 'FILES_CONFIRMED', files: 2, saidBy: 'Rita Receptionist' },
      n: { event: 'FILES_CONFIRMED', files: 2 },
      o: { event: 'FILE_NOT_THEIRS', files: 1 },
      p: { event: 'SENT_FILE_REMOVED', files: 1 },
      q: { event: 'FILES_RECEIVED', files: 1 },
      r: { event: 'FILES_RECEIVED', files: 12, leftOut: 1 },
      s: { event: 'FILES_RECEIVED', files: 1, leftOut: 2 },
      t: { event: 'FILES_RECEIVED' },
      u: { event: 'RECEIPT_NOT_DELIVERED' },
      v: { event: 'FILE_DOWNLOADED', file: 3, round: 1 },
      w: { event: 'FILE_DOWNLOADED', file: 1, round: 2 },
      // A later server knows more than this page, or an earlier one less.
      x: { event: 'FILE_DOWNLOADED' },
      y: { event: 'ARRIVAL_EMAIL_NOT_DELIVERED' },
    };
    answers[OPEN] = one({ history: Object.entries(more).map(([id, what]) => entry(id, what)) });
    await open('/requests/one');
    expect(
      Object.keys(more).map((id) => document.getElementById(id)?.querySelector('p')?.textContent),
    ).toEqual([
      "These files from the Old Practice weren't accepted: 2 with a password.",
      "These files from the Old Practice weren't accepted: 1 for another reason.",
      "Files from the Old Practice weren't accepted.",
      "These files from the Old Practice weren't accepted: 1 that seemed to be for another patient.",
      "These files from the Old Practice weren't accepted: 2 that seemed to be about more than one patient.",
      "The Old Practice chose to go on without 1 file that wasn't accepted.",
      "The Old Practice chose to go on without 2 files that weren't accepted.",
      'The Old Practice took its files back.',
      'None of 2 files was accepted, so the Old Practice must send others.',
      'Nobody answered in time what was asked about the files, so they were all deleted.',
      "The check of the files wasn't finished in time, so 3 files were deleted.",
      "The files of the Old Practice couldn't go on, so it must send files again.",
      'The check of the files is taking longer than usual.',
      "Rita Receptionist at Harbour Medical said that 1 file is Zoë Invented's.",
      "Rita Receptionist at Harbour Medical said that 2 files are Zoë Invented's.",
      "Somebody at Harbour Medical said that 2 files are Zoë Invented's.",
      "The Old Practice removed a file, because it was someone else's.",
      'The Old Practice removed a file that it had sent.',
      'Your practice received 1 file from the Old Practice.',
      'Your practice received 12 files from the Old Practice. 1 file was left out.',
      'Your practice received 1 file from the Old Practice. 2 files were left out.',
      'Your practice received the files.',
      "The email with the receipt couldn't be delivered to the Old Practice. Your practice has the files all the same.",
      'File 3 was downloaded.',
      'File 1 of round 2 was downloaded.',
      'A file was downloaded.',
      "The email that files have arrived couldn't be delivered to your practice. The files are here all the same.",
    ]);
  });

  it.each([
    ['NOT_THEIRS', "The Old Practice removed its files, because they were someone else's."],
    ['CANCELLED', 'The Old Practice stopped its sending and took its files back.'],
  ])('say why the files were taken back: %s', async (takenBack, says) => {
    answers[OPEN] = one({ status: 'OPENED', takenBack });
    const page = await open('/requests/one');
    expect(text()).toContain(says);
    page.unmount();
    // A later server knows another reason.
    answers[OPEN] = one({ status: 'OPENED', takenBack: 'LATER' });
    await open('/requests/one');
    expect(text()).not.toContain('took its files');
    expect(screen.queryByRole('heading', { name: 'Files of the Old Practice' })).toBeNull();
  });

  it('say what else was not accepted when the last file was for somebody else', async () => {
    const refusedToo = [
      { why: 'PASSWORD', count: 2 },
      { why: 'VIRUS', count: 1 },
    ];
    answers[OPEN] = one({ status: 'OPENED', takenBack: 'NOT_THEIRS', refusedToo });
    await open('/requests/one');
    expect(text()).toContain(
      "The Old Practice removed its files, because they were someone else's. These other files weren't accepted: 2 with a password and 1 with a virus.",
    );
  });

  it('say how many the practice received and what is missing, and never which', async () => {
    const received = { at: '2026-12-24T01:00:00Z', files: 1, leftOut: [] };
    answers[OPEN] = one({ status: 'RECEIVED', received });
    const page = await open('/requests/one');
    expect(text()).toMatch(/1 file received on .*2026.*\./);
    expect(text()).not.toContain('Incomplete');
    page.unmount();
    const leftOut = [
      { why: 'PASSWORD', count: 2 },
      { why: 'VIRUS', count: 1 },
    ];
    answers[OPEN] = one({ status: 'RECEIVED', received: { ...received, files: 12, leftOut } });
    await open('/requests/one');
    expect(text()).toMatch(/12 files received on .*2026/);
    expect(text()).toContain(
      'Incomplete: 3 files were left out: 2 with a password and 1 with a virus.',
    );
    // The server names no file here, so there is nothing to download.
    expect(screen.queryByRole('button', { name: /[Dd]ownload/ })).toBeNull();
  });

  it('say that files are checked, and whether the Old Practice must answer', async () => {
    const checked = { sentAt: '2026-12-24T01:00:00Z', questions: 0 };
    answers[OPEN] = one({ status: 'BEING_CHECKED', checked });
    const page = await open('/requests/one');
    expect(screen.getByRole('heading', { name: 'Files of the Old Practice' })).toBeTruthy();
    expect(text()).toMatch(/Files were sent on .*2026.* and are being checked\./);
    expect(text()).not.toContain('must answer');
    page.unmount();
    answers[OPEN] = one({ status: 'BEING_CHECKED', checked: { ...checked, questions: 2 } });
    await open('/requests/one');
    expect(text()).toContain('The Old Practice must answer a question about 2 files.');
    // Its email isn't due yet.
    expect(text()).not.toMatch(/was told|gets an email|by email/);
  });

  it.each([
    ['EMAILED', 'The Old Practice was told.'],
    ['NOT_TOLD', "We couldn't tell the Old Practice by email. Please phone it: (02) 5550 1234."],
  ])('say what became of the email while it must answer (%s)', async (told, words) => {
    const checked = { sentAt: '2026-12-24T01:00:00Z', questions: 1, told };
    answers[OPEN] = one({ status: 'BEING_CHECKED', checked });
    await open('/requests/one');
    expect(text()).toContain(`The Old Practice must answer a question about 1 file. ${words}`);
  });

  it.each([
    [
      'NO_ANSWER',
      'EMAILED',
      'Nobody answered in time what was asked about the files, so they were all deleted. The Old Practice must send them again. The Old Practice was told.',
    ],
    [
      'NOT_CHECKED',
      'NOT_TOLD',
      "The check of the files wasn't finished in time, so they were all deleted. The Old Practice must send them again. We couldn't tell the Old Practice by email. Please phone it: (02) 5550 1234.",
    ],
  ])('say that the files were deleted, and why (%s)', async (why, told, words) => {
    answers[OPEN] = one({ status: 'OPENED', deleted: { why, told } });
    await open('/requests/one');
    expect(screen.getByRole('heading', { name: 'Files of the Old Practice' })).toBeTruthy();
    expect(text()).toContain(words);
  });

  it.each([
    ['EMAILED', 'The Old Practice was told.'],
    ['WAITING', 'The Old Practice gets an email about it.'],
    ['NOT_TOLD', "We couldn't tell the Old Practice by email. Please phone it: (02) 5550 1234."],
  ])('say that no file was accepted, and what became of the email (%s)', async (told, words) => {
    const reasons = [
      { why: 'VIRUS', count: 1 },
      { why: 'PASSWORD', count: 2 },
    ];
    answers[OPEN] = one({ status: 'OPENED', notAccepted: { reasons, told } });
    await open('/requests/one');
    expect(text()).toContain(
      `The files weren't accepted: 1 with a virus and 2 with a password. ${words}`,
    );
  });

  it.each(['SENT', 'OPENED', 'BEING_CHECKED'])(
    'say that they may be wrong themselves when a file was for somebody else (%s)',
    async (status) => {
      const words =
        'Compare the name and date of birth in this request with your own file. If they are wrong, the patient must sign a new form.';
      const of = (why: string, count: number) => ({ why, count });
      for (const [perhapsWrong, says] of [
        [
          [of('OTHER_PERSON', 1)],
          "A file wasn't accepted, because it seemed to be for another patient.",
        ],
        [
          [of('SEVERAL_PEOPLE', 1)],
          "A file wasn't accepted, because it seemed to be about more than one patient.",
        ],
        [
          [of('SEVERAL_PEOPLE', 2), of('OTHER_PERSON', 3)],
          "3 files weren't accepted, because they seemed to be for another patient. 2 files weren't accepted, because they seemed to be about more than one patient.",
        ],
      ] as const) {
        answers[OPEN] = one({ status, perhapsWrong });
        await open('/requests/one');
        expect(screen.getByRole('heading', { name: 'Files of the Old Practice' })).toBeTruthy();
        expect(text()).toContain(`${says} ${words}`);
        cleanup();
      }
      answers[OPEN] = one({ status });
      await open('/requests/one');
      expect(text()).not.toContain(words);
    },
  );

  it('tell what happened in plain sentences', async () => {
    const change = { event: 'REQUEST_STATUS_CHANGED' };
    const ON_TABLET = { device: 'TABLET' };
    const PATIENT = { signedBy: 'PATIENT' };
    const history = [
      entry('1', { event: 'SOMETHING_NEW' }),
      entry('2', { actor: 'VISITOR', name: null }),
      entry('3', { ...change, from: 'SENT', to: 'CLOSED', closedReason: 'EXPIRED' }),
      entry('4', { ...change, from: 'READY_TO_SEND', to: 'SENT' }),
      entry('5', { ...change, to: 'WAITING_FOR_SIGNATURE' }),
      entry('6', { ...change, actor: 'SERVER_COMMAND', name: null }),
      entry('7', { event: 'SIGNING_PACK_CHANGED', changed: ['EMAIL', 'PHONE'] }),
      entry('8', { event: 'SIGNING_PACK_CHANGED', name: null }),
      entry('8b', { event: 'SIGNING_PACK_PREPARED', actor: 'PERSON_OUTSIDE', name: null }),
      // A later server knows more than this page.
      entry('8c', { event: null, actor: null, name: null }),
      entry('8d', { ...change, to: 'LATER', actor: 'LATER', name: null }),
      entry('8e', { event: 'SIGNING_PACK_CHANGED', changed: ['LATER'] }),
      entry('9', { event: 'SIGNING_PACK_PREPARED' }),
      entry('10', { ...ON_TABLET, event: 'SIGNING_CODE_SHOWN' }),
      entry('11', { ...ON_TABLET, event: 'SIGNING_OPENED', actor: 'VISITOR', name: null }),
      entry('12', { ...ON_TABLET, event: 'SIGNING_RETURNED', problem: 'NAME' }),
      entry('13', { ...ON_TABLET, event: 'SIGNING_RETURNED', problem: 'LATER' }),
      entry('14', { ...ON_TABLET, event: 'SIGNING_ENDED', formEnded: 'TIMED_OUT' }),
      entry('15', { ...ON_TABLET, event: 'SIGNING_ENDED', formEnded: 'LATER' }),
      entry('16', { ...ON_TABLET, event: 'SIGNING_ENDED', formEnded: 'REPLACED', wrongDates: 1 }),
      entry('17', {
        ...ON_TABLET,
        event: 'SIGNING_ENDED',
        formEnded: 'WRONG_ANSWERS',
        wrongDates: 5,
      }),
      entry('18', { ...ON_TABLET, event: 'SIGNING_ENDED', formEnded: 'LEFT', wrongDates: 0 }),
      // A later server knows another device.
      entry('19', { event: 'SIGNING_OPENED', device: 'LATER' }),
      entry('20', { event: 'SIGNING_CODE_SHOWN', device: 'PHONE' }),
      entry('21', { event: 'SIGNING_ENDED', device: 'PHONE', formEnded: 'TIMED_OUT' }),
      entry('22', { event: 'SIGNING_RETURNED', device: 'PHONE', problem: 'NAME' }),
      entry('23', { event: 'SIGNING_FINISHED', device: 'PHONE', ...PATIENT, method: 'TYPED' }),
      entry('24', { event: 'SIGNING_FINISHED', device: 'PHONE', ...PATIENT }),
      entry('25', {
        ...{ ...ON_TABLET, event: 'SIGNING_FINISHED' },
        ...{ signedBy: 'PATIENT_WITH_HELP', method: 'DRAWN' },
      }),
      entry('26', {
        ...{ ...ON_TABLET, event: 'SIGNING_FINISHED' },
        ...{ signedBy: 'SOMEONE_ELSE', method: 'TYPED' },
      }),
      // A later server knows somebody else who signs. It is never said to be the patient.
      entry('27', {
        ...{ ...ON_TABLET, event: 'SIGNING_FINISHED' },
        ...{ signedBy: 'LATER', method: 'TYPED' },
      }),
      entry('28', { event: 'SIGNER_CHECKED' }),
      entry('29', { event: 'SIGNER_CHECK_CORRECTED' }),
      entry('30', { event: 'PRIVATE_PERSON_CHECKED', checkAfter: 'PHOTO_ID_IN_PERSON' }),
      entry('31', {
        ...{ event: 'PRIVATE_PERSON_CHECK_CHANGED', checkBefore: 'PHOTO_ID_IN_PERSON' },
        checkAfter: 'MATCHED',
      }),
      entry('32', { event: 'PRIVATE_PERSON_CHECK_WITHDRAWN', checkBefore: 'MATCHED' }),
      entry('33', { event: 'PRIVATE_PERSON_CHECK_ENDED', checkBefore: 'PHOTO_ID_ON_VIDEO_CALL' }),
      entry('35', { event: 'PRIVATE_PERSON_NOT_BELIEVED', checkBefore: 'MATCHED' }),
      // A later release can know another kind, which the server leaves out.
      entry('36', { event: 'PRIVATE_PERSON_CHECKED' }),
      entry('37', { event: 'PRIVATE_PERSON_CHECK_CHANGED', checkAfter: 'MATCHED' }),
      entry('38', { event: 'PRIVATE_PERSON_CHECK_CHANGED', checkBefore: 'MATCHED' }),
      entry('39', { event: 'PRIVATE_PERSON_CHECKED', checkAfter: 'LATER' }),
      entry('40', { event: 'SIGNING_LINK_EMAILED' }),
      ...['FAILED', 'UNCLEAR', 'TOO_LATE', 'MARKED_BEFORE', 'NOT_TRIED'].map((emailProblem) =>
        entry(`41 ${emailProblem}`, { event: 'SIGNING_LINK_RETURNED', emailProblem }),
      ),
      ...['RETURNED', 'NO_MAILBOX', 'COMPLAINT', 'LATER'].map((emailProblem) =>
        entry(`41 ${emailProblem}`, { event: 'SIGNING_LINK_RETURNED', emailProblem }),
      ),
      ...['NOT_TRIED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT'].map((emailProblem) =>
        entry(`41 earlier ${emailProblem}`, {
          ...{ event: 'SIGNING_LINK_RETURNED', emailProblem, earlierSending: true },
        }),
      ),
      entry('42', { event: 'SIGNING_OPENED', device: 'EMAIL' }),
      ...['UNUSED', 'REPLACED', 'CHANGED', 'ACCESS_ENDED', 'NOT_POSSIBLE', 'LATER'].map(
        (formEnded) =>
          entry(`43 ${formEnded}`, { event: 'SIGNING_ENDED', device: 'EMAIL', formEnded }),
      ),
      entry('44', {
        ...{ event: 'SIGNING_ENDED', device: 'EMAIL', formEnded: 'WRONG_ANSWERS', wrongDates: 5 },
      }),
      entry('45', { event: 'SIGNING_FINISHED', device: 'EMAIL', ...PATIENT, method: 'DRAWN' }),
      entry('46', { event: 'SIGNING_RETURNED', device: 'EMAIL', problem: 'NAME' }),
      entry('34', {
        ...{ ...change, from: 'READY_TO_SEND', to: 'CLOSED', closedReason: 'CLOSED_BY_STAFF' },
        choice: 'NOT_BELIEVED',
      }),
      // On paper.
      ...['FORM_PRINTED', 'PAPER_FORM_CONFIRMED'].flatMap((event) => [
        entry(`47 ${event}`, { event, version: 2 }),
        entry(`48 ${event}`, { event }),
      ]),
      entry('49', { event: 'PAPER_FORM_ATTACHED' }),
      entry('50', { event: 'PAPER_FORM_OPENED' }),
      ...['PHONE', 'EMAIL'].map((device) =>
        entry(`51 ${device}`, { event: 'SIGNING_ENDED', device, formEnded: 'SIGNED_ON_PAPER' }),
      ),
      entry('52', { event: 'SIGNED_FORM_COPY_SAVED', actor: 'VISITOR', name: null }),
    ];
    answers[OPEN] = one({ history });
    await open('/requests/one');
    // In Sydney, where the practice is, it was the next day.
    const when = '24 December 2026, 12:30 am, ';
    const MATCHED = words.patientCheck.kind.MATCHED;
    expect(rows().map((row) => row.replace(/\s/g, ' '))).toEqual([
      `Something changed.${when}Kim Invented`,
      `Something changed.${when}somebody who wasn't signed in`,
      `The Request ended. Closed: the link for the Old Practice expired.${when}Kim Invented`,
      `The status changed from "Ready to send" to "Sent".${when}Kim Invented`,
      `The status is now: Waiting for signature.${when}Kim Invented`,
      `The status was changed.${when}FilesAcross`,
      `These details were changed: email address and phone number.${when}Kim Invented`,
      `The details of the Request were changed.${when}somebody in your practice whose name isn't known`,
      `The Request was prepared.${when}somebody outside your practice`,
      `Something changed.${when}somebody`,
      `The status was changed.${when}somebody`,
      `The details of the Request were changed.${when}Kim Invented`,
      `The Request was prepared.${when}Kim Invented`,
      `A code for the tablet was shown.${when}Kim Invented`,
      `The form was opened on the tablet, with the right date of birth.${when}somebody who wasn't signed in`,
      `The form was sent back from the tablet. Whoever read the form says that a name isn't right.${when}Kim Invented`,
      `The form was sent back from the tablet, because something isn't right.${when}Kim Invented`,
      `The form was closed on the tablet, because its time was over.${when}Kim Invented`,
      `The form was closed on the tablet without a signature.${when}Kim Invented`,
      `The form was closed on the tablet, because a new code was shown. 1 wrong date of birth was typed.${when}Kim Invented`,
      `The form was locked on the tablet, after too many wrong dates of birth. 5 wrong dates of birth were typed.${when}Kim Invented`,
      `The form was closed on the tablet, because somebody left the page.${when}Kim Invented`,
      `The form was opened on another device, with the right date of birth.${when}Kim Invented`,
      `A code for a personal phone was shown.${when}Kim Invented`,
      `The form was closed on a personal phone, because its time was over.${when}Kim Invented`,
      `The form was sent back from a personal phone. Whoever read the form says that a name isn't right.${when}Kim Invented`,
      `The patient signed the form on a personal phone, with a typed name.${when}Kim Invented`,
      `The form was signed on a personal phone.${when}Kim Invented`,
      `The patient signed the form on the tablet, with a drawn signature. Somebody helped them.${when}Kim Invented`,
      `Somebody else signed the form for the patient on the tablet, with a typed name.${when}Kim Invented`,
      `The form was signed on the tablet.${when}Kim Invented`,
      `The check of whoever signed for the patient was recorded.${when}Kim Invented`,
      `The check of whoever signed for the patient was corrected.${when}Kim Invented`,
      `The check of the patient was recorded. Photo ID seen in person.${when}Kim Invented`,
      `The check of the patient was changed. Before: Photo ID seen in person. Now: ${MATCHED}.${when}Kim Invented`,
      `The check of the patient was withdrawn. It was: ${MATCHED}.${when}Kim Invented`,
      `The check of the patient ended, because the full name or the date of birth was changed. It was: Photo ID seen on a video call.${when}Kim Invented`,
      `The check of the patient ended, because a Request of this signature was closed: somebody didn't believe that this person is the patient. It was: ${MATCHED}.${when}Kim Invented`,
      `The check of the patient was recorded.${when}Kim Invented`,
      `The check of the patient was changed.${when}Kim Invented`,
      `The check of the patient was changed.${when}Kim Invented`,
      `The check of the patient was recorded.${when}Kim Invented`,
      `The form was emailed to whoever signs it.${when}Kim Invented`,
      `The email with the form didn't leave.${when}Kim Invented`,
      `Nobody knows whether the email with the form left.${when}Kim Invented`,
      `The email with the form didn't leave in time, and the day that it names is over.${when}Kim Invented`,
      `The email with the form didn't leave, because an earlier one was marked as spam at the same address.${when}Kim Invented`,
      `The email with the form didn't leave.${when}Kim Invented`,
      `The email with the form came back.${when}Kim Invented`,
      `The email with the form came back, because there is no such address.${when}Kim Invented`,
      `The email with the form was marked as spam.${when}Kim Invented`,
      `There is a problem with the email that brought the form.${when}Kim Invented`,
      `An earlier email with the form didn't leave.${when}Kim Invented`,
      `An earlier email with the form came back.${when}Kim Invented`,
      `An earlier email with the form came back, because there is no such address.${when}Kim Invented`,
      `An earlier email with the form was marked as spam.${when}Kim Invented`,
      `The form was opened on a device, from a link that was emailed, with the right date of birth.${when}Kim Invented`,
      `The link to the emailed form ended, because its time was over.${when}Kim Invented`,
      `The link to the emailed form ended, because the form was emailed again.${when}Kim Invented`,
      `The link to the emailed form ended, because the form was changed.${when}Kim Invented`,
      `The link to the emailed form ended, because the sign-in of whoever emailed it was reset.${when}Kim Invented`,
      `The link to the emailed form ended, because it couldn't be signed any more.${when}Kim Invented`,
      `The form was closed on a device, from a link that was emailed without a signature.${when}Kim Invented`,
      `The link to the emailed form was locked, after too many wrong dates of birth. 5 wrong dates of birth were typed.${when}Kim Invented`,
      `The patient signed the form on a device, from a link that was emailed, with a drawn signature.${when}Kim Invented`,
      `The form was sent back, from a link that was emailed. ${words.signing.correction.NAME}${when}Kim Invented`,
      `The Request ended. Closed by your practice: We don't believe that this person is the patient.${when}Kim Invented`,
      `Version 2 of the form was opened to print it.${when}Kim Invented`,
      `The form was opened to print it.${when}Kim Invented`,
      `The scan of version 2 was confirmed as the signed form.${when}Kim Invented`,
      `The scan was confirmed as the signed form.${when}Kim Invented`,
      `A scan of the form on paper was attached.${when}Kim Invented`,
      `The scan of the form on paper was opened.${when}Kim Invented`,
      `The form was closed on a personal phone, because one of its Requests was signed on paper.${when}Kim Invented`,
      `The link to the emailed form ended, because one of its Requests was signed on paper.${when}Kim Invented`,
      `The signed form was given to the old practice.${when}somebody who wasn't signed in`,
    ]);
  });

  it('have words for all that the server can say', () => {
    const { components } = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as {
      components: { schemas: Record<string, { enum?: string[] }> };
    };
    const known = (name: string) => components.schemas[name]?.enum?.toSorted();
    expect(Object.keys(words.history.event).toSorted()).toEqual(known('RequestEvent'));
    expect(Object.keys(words.history.part).toSorted()).toEqual(known('PackPart'));
    expect(Object.keys(words.sending.reminders.why).toSorted()).toEqual(known('NoReminder'));
    expect(Object.keys(words.history.actor).toSorted()).toEqual(known('HistoryActor'));
    // The page that gives a form back records why with it, and a signature is an event of its own.
    expect(Object.keys(words.history.formEnded).toSorted()).toEqual(
      known('EndReason')?.filter(
        (one) => one !== 'SIGNED' && one !== 'RETURNED' && one !== 'UNUSED' && one !== 'CHANGED',
      ),
    );
    // Only a code can time out, be left or be replaced by another one in the same browser.
    expect(known('EndReason')).toEqual(
      expect.arrayContaining(Object.keys(words.history.linkEnded)),
    );
    // What was said is corrected already, and the server says that separately.
    const states = Object.keys(words.emailForm.state).filter((one) => one !== 'RETURNED_BEFORE');
    expect(states.toSorted()).toEqual(known('FormLinkState'));
    expect(Object.keys(words.emailForm.problem).toSorted()).toEqual(known('FormEmailProblem'));
    expect(Object.keys(words.history.linkEmail).toSorted()).toEqual(known('FormEmailProblem'));
    expect(Object.keys(words.history.signed).toSorted()).toEqual(known('SignedBy'));
    for (const methods of Object.values(words.history.signed)) {
      expect(Object.keys(methods).toSorted()).toEqual(known('SigningMethod'));
    }
    expect(Object.keys(words.signer.authority).toSorted()).toEqual(known('Authority'));
    expect(Object.keys(words.signer.wrong).toSorted()).toEqual(known('WrongSignerCheck'));
    expect(Object.keys(words.signing.correction).toSorted()).toEqual(known('FormProblem'));
    // Nothing to say when none was shown, or somebody sent it back.
    expect(Object.keys(words.signing.stage).toSorted()).toEqual(
      known('Stage')?.filter((one) => one !== 'NOT_OPEN'),
    );
    // No code of the practice is for a form that is emailed, or on the public page.
    const withCode = known('SigningDevice')?.filter(
      (one) => one !== 'EMAIL' && one !== 'PUBLIC_PAGE',
    );
    expect(Object.keys(words.signing.show).toSorted()).toEqual(withCode);
    expect(Object.keys(words.signing.scan).toSorted()).toEqual(withCode);
    const devices = Object.keys(words.signing.device).filter((one) => one !== 'OTHER');
    expect(devices.toSorted()).toEqual(known('SigningDevice'));
    expect(Object.keys(words.request.status).toSorted()).toEqual(known('Status'));
    expect(Object.keys(words.request.closed).toSorted()).toEqual(known('ClosedReason'));
    expect(Object.keys(words.stop.choice).toSorted()).toEqual(known('CloseChoice'));
    expect(Object.keys(words.missing.why).toSorted()).toEqual(known('NotSent'));
    expect(known('NotSent')).toEqual(expect.arrayContaining(known('MissingForSending') ?? []));
    expect(Object.keys(words.sending.email).toSorted()).toEqual(known('EmailState'));
    expect(Object.keys(words.patientCheck.kind).toSorted()).toEqual(known('PatientCheckKind'));
    expect(['RECORDED', ...Object.keys(words.patientCheck.ended)].toSorted()).toEqual(
      known('PatientCheckState'),
    );
  });

  it('show an earlier part of a long History, for the same opening', async () => {
    answers[OPEN] = one({ moreHistory: true });
    await open('/requests/one');
    answers[EARLIER] = () => Response.json({ history: [entry('earlier')], moreHistory: false });
    await press('Show earlier entries');
    expect(bodies(EARLIER)).toEqual([
      { before: 'newest', openedBy: EMAIL, page: bodies(OPEN)[0]?.page },
    ]);
    expect(pages().size).toBe(1);
    expect(rows()).toHaveLength(2);
    expect(document.activeElement?.id).toBe('earlier');
    expect(screen.queryByRole('button', { name: 'Show earlier entries' })).toBeNull();
  });

  it('are opened again only when the page was left', async () => {
    answers[OPEN] = unreachable;
    await open('/requests/one');
    answers[OPEN] = one();
    await press('Try again');
    expect(text()).toContain('Zoë Invented');
    // A moment without an answer about the session, and a reload.
    answers['GET session'] = as('STAFF');
    cleanup();
    vi.spyOn(performance, 'getEntriesByType').mockReturnValue([
      { type: 'reload' } as PerformanceNavigationTiming,
    ]);
    startOpenedPage();
    await open('/requests/one');
    expect(pages().size).toBe(1);

    // The list, and back.
    await follow('All requests');
    window.history.back();
    await act(() => vi.advanceTimersByTimeAsync(100));
    await pass(0);
    expect(heading()).toBe('Request');
    expect(pages().size).toBe(2);

    // Another tab, or the address again.
    cleanup();
    vi.spyOn(performance, 'getEntriesByType').mockReturnValue([
      { type: 'navigate' } as PerformanceNavigationTiming,
    ]);
    startOpenedPage();
    await open('/requests/one');
    expect(pages().size).toBe(3);

    // Somebody signs in again.
    answers['GET session'] = signedOut;
    await pass(3000);
    expect(heading()).toBe('Sign in');
    answers['GET session'] = as('STAFF');
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(heading()).toBe('Request');
    expect(pages().size).toBe(4);
    vi.restoreAllMocks();
  });

  it('say when too many were opened, and when one is not there', async () => {
    answers[OPEN] = () =>
      Response.json(
        {
          ...{ type: 'about:blank', status: 429, code: 'opening-limit' },
          nextAt: '2026-12-24T02:00:00Z',
        },
        { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
      );
    await open('/requests/one');
    expect(reason().replace(/\s/g, ' ')).toContain('at 1:00 pm on 24 December 2026');
    cleanup();
    answers[OPEN] = problem(404, 'not-found');
    await open('/requests/one');
    expect(reason()).toBe("This Request wasn't found in your practice.");
    expect(heading()).toBe('Request');
  });

  it('show only a Practice Admin who opened one', async () => {
    await open('/requests/one');
    expect(text()).not.toMatch(/viewed by|who opened/i);
    cleanup();
    answers['GET session'] = as('PRACTICE_ADMIN');
    await open('/requests/one');
    expect(times(VIEWED)).toBe(0);
    answers[VIEWED] = unreachable;
    await press('Show who opened this Request');
    expect(document.activeElement?.textContent).toBe('Viewed by');
    expect(reason()).toMatch(/server didn't answer/);
    const opening = (id: string, name?: string) => ({ id, name, at: '2026-12-23T13:30:00Z' });
    answers[VIEWED] = () =>
      Response.json({ openings: [opening('x', 'Kim Invented'), opening('y')], more: true });
    await press('Try again');
    expect(text().replace(/\s/g, ' ')).toContain('Kim Invented, 24 December 2026, 12:30 am');
    answers[`${VIEWED}?before=y`] = () =>
      Response.json({ openings: [opening('z', 'Lee Invented')], more: false });
    await press('Show earlier ones');
    expect(document.activeElement?.textContent).toContain('Lee Invented');

    // Made Staff meanwhile.
    answers['GET session'] = as('STAFF');
    await pass(3000);
    expect(heading()).toBe('Request');
    expect(text()).not.toMatch(/viewed by|Lee Invented/i);
  });

  it('are marked when their clinic was rejected, or is on the form twice', async () => {
    answers[LIST] = list([
      row('bad', { rejected: true }),
      row('double', { twice: true, namedAs: 'Harbor Med' }),
      row('usual'),
    ]);
    await open('/requests');
    const [bad, double, usual] = rows();
    expect(bad).toContain(words.requests.entryRejected);
    expect(bad).not.toContain(words.requests.entryTwice);
    expect(double).toContain(words.requests.entryTwice);
    expect(double).toContain('On the form: Harbor Med');
    expect(usual).not.toContain(words.requests.entryRejected);
    expect(usual).not.toContain(words.requests.entryTwice);
  });

  describe('and the signed form', () => {
    const SAVE = `POST practices/${PRACTICE}/signing-packs/pack-of-one/signed-form/open`;
    let saved: { name: string; content: Blob | undefined }[];

    beforeEach(() => {
      answers[OPEN] = one({ status: 'READY_TO_SEND', signedForm: SIGNED_FORM });
      saved = [];
      let content: Blob | undefined;
      vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => {
        content = blob as Blob;
        return 'blob:invented';
      });
      vi.spyOn(URL, 'revokeObjectURL').mockReturnValue();
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
        this: HTMLAnchorElement,
      ) {
        saved.push({ name: this.download, content });
      });
    });

    it('say when and how it was signed, and save it as it is', async () => {
      answers[SAVE] = () =>
        new Response('<p>Signed</p>', { headers: { 'Content-Type': 'application/octet-stream' } });
      await open('/requests/one');
      expect(text()).toContain(
        'Signed with a drawn signature on 24 December 2026, 12:30 am, on the tablet.',
      );
      await press('Save the signed form');
      expect(asked.find(({ what }) => what === SAVE)?.body).toEqual({ openedBy: EMAIL });
      expect(saved.map(({ name }) => name)).toEqual(['signed-form-7KQ-4TX.html']);
      expect(await saved[0]?.content?.text()).toBe('<p>Signed</p>');
      expect(text()).toContain('Your browser saves the file now.');
      expect(reason()).toBe('');
    });

    it.each<[string, Answer, RegExp]>([
      ['it changed', problem(409, 'signed-form-changed'), /isn't what was signed any more/],
      ['the server is unreachable', unreachable, /server didn't answer/],
      ['the store is away', problem(503, 'temporarily-unavailable'), /server didn't answer/],
      ['it is not there', problem(404, 'not-found'), /wasn't found in your practice/],
      ['the practice is suspended', problem(403, 'practice-suspended'), /is suspended/],
      [
        'there were too many',
        () =>
          Response.json(
            { status: 429, code: 'opening-limit', nextAt: '2026-12-24T13:30:00Z' },
            { status: 429 },
          ),
        /opened too many Requests within 24 hours/,
      ],
    ])('say why it is not opened: %s', async (_, answer, words) => {
      answers[SAVE] = answer;
      await open('/requests/one');
      await press('Save the signed form');
      await pass(0);
      expect(reason()).toMatch(words);
      expect(saved).toEqual([]);
      expect(text()).not.toContain('Your browser saves');
      expect(screen.getByRole('button', { name: 'Save the signed form' })).toBeTruthy();
    });

    it('lead to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      answers[SAVE] = problem(401, 'not-signed-in');
      answers['GET session'] = signedOut;
      await press('Save the signed form');
      await pass(0);
      expect(heading()).toBe('Sign in');
      expect(saved).toEqual([]);
    });

    it('say nothing about a form that nobody signed', async () => {
      answers[OPEN] = one();
      await open('/requests/one');
      expect(text()).not.toContain('Signed form');
    });
  });

  describe('and whoever signed or helped', () => {
    const CHECK = `POST practices/${PRACTICE}/signing-packs/pack-of-one/signer-check`;
    const PACK = `POST practices/${PRACTICE}/signing-packs/pack-of-one/open`;
    const SIGNER = {
      ...{ name: 'Ada Invented', authority: 'PARENT', words: null },
      ...{ email: 'ada@home.example', phone: '0491570156', isNamedLikePatient: false },
    };
    const SEEN = 'Driver licence with the same name';
    const check = (version: number, seen = SEEN, by = 'Kim Invented') => ({
      ...{ version, seen, by },
      at: '2026-12-23T13:30:00Z',
    });
    const UNCHECKED = { signer: SIGNER, canCheck: true };
    const signedBy = (more: object = {}, missing = ['SIGNER_CHECK']) =>
      one({
        status: 'READY_TO_SEND',
        missing,
        signedForm: { ...SIGNED_FORM, ...UNCHECKED, ...more },
      });
    /** The Requests as their form has them. */
    const pack = (more: object = {}, others: object = {}) => ({
      ...{ id: 'pack-of-one', version: 2, state: 'SIGNED', name: 'Zoë Invented' },
      ...{ dateOfBirth: '2015-04-03', someoneElseSigns: true, phone: '0491570006' },
      ...{ canCheckPatient: false, missing: 'check' in more ? [] : ['SIGNER_CHECK'] },
      requests: [
        {
          ...{ id: 'one', reference: '7KQ-4TX', status: 'READY_TO_SEND' },
          oldPractice: ONE.oldPractice,
        },
      ],
      signedForm: { ...SIGNED_FORM, ...UNCHECKED, ...more },
      ...others,
    });
    const field = () => screen.getByLabelText<HTMLTextAreaElement>('What did you see?');
    const missing = () =>
      text().includes('The check of who signed, and that they may sign for the patient');
    async function record(typed: string) {
      fireEvent.change(field(), { target: { value: typed } });
      await press('Record the check');
    }

    it('are not mentioned when the patient signed alone', async () => {
      answers[OPEN] = one({ status: 'READY_TO_SEND', signedForm: SIGNED_FORM });
      await open('/requests/one');
      expect(text()).not.toMatch(/helped|Who signed|did you see/);
    });

    it('are named, and nothing is missing when the patient signed with help', async () => {
      answers[OPEN] = one({
        status: 'READY_TO_SEND',
        signedForm: { ...SIGNED_FORM, helper: 'Bo Invented' },
      });
      await open('/requests/one');
      expect(screen.getByRole('heading', { name: 'Who helped the patient' })).toBeTruthy();
      expect(text()).toContain('Bo Invented');
      expect(missing()).toBe(false);
      expect(otherBoxes()).toEqual([]);
    });

    it.each([
      ['PARENT', null, 'Parent'],
      ['GUARDIAN', null, 'Guardian'],
      ['ATTORNEY', null, 'Attorney, under a power of attorney'],
      ['OTHER', 'Aunt with a court order', 'Other, in their own words: Aunt with a court order'],
      ['LATER', null, 'Something else'],
    ])('are shown with what they signed as: %s', async (authority, own, shown) => {
      answers[OPEN] = signedBy({ signer: { ...SIGNER, authority, words: own } });
      await open('/requests/one');
      const facts = screen.getByRole('heading', { name: 'Who signed for the patient' })
        .parentElement?.textContent;
      for (const fact of ['Ada Invented', shown, 'ada@home.example', '0491 570 156']) {
        expect(facts).toContain(fact);
      }
      expect(missing()).toBe(true);
    });

    it('are checked, and then nothing is missing any more', async () => {
      answers[OPEN] = signedBy();
      await open('/requests/one');
      expect(field().getAttribute('aria-describedby')).toBeTruthy();
      expect(text()).toContain('Never write the number of a document here');
      answers[CHECK] = () => {
        answers[OPEN] = signedBy({ check: check(1) }, []);
        return Response.json(check(1));
      };
      await record(SEEN);
      expect(bodies(CHECK)).toEqual([{ version: 0, typedBy: EMAIL, seen: SEEN }]);
      expect(missing()).toBe(false);
      expect(text()).toContain('The check is recorded.');
      expect(text().replace(/\s/g, ' ')).toContain(
        `${SEEN}24 December 2026, 12:30 am, Kim Invented`,
      );
      expect(otherBoxes()).toEqual([]);
      expect(pages().size).toBe(1);

      await press('Correct the check');
      expect(document.activeElement).toBe(field());
      expect(field().value).toBe(SEEN);
      answers[CHECK] = () => Response.json(check(2, 'Passport with the same name'));
      await record('Passport with the same name');
      expect(bodies(CHECK)[1]).toMatchObject({ version: 1 });
      // Also while the page still has the earlier one.
      expect(text()).toContain('Passport with the same name');
    });

    it('show that it is recorded also when the page cannot ask again', async () => {
      answers[OPEN] = signedBy();
      await open('/requests/one');
      answers[OPEN] = unreachable;
      answers[CHECK] = () => Response.json(check(1));
      await record(SEEN);
      expect(missing()).toBe(false);
      expect(text()).toContain(SEEN);
    });

    it.each([
      ['MISSING', /^Write what you saw/],
      ['TOO_LONG', /500 characters at most/],
      ['LOOKS_LIKE_NUMBER', /seems to have the number of a document in it. Take out every long/],
    ])('are not checked with what is refused: %s', async (why, words) => {
      answers[OPEN] = signedBy();
      await open('/requests/one');
      answers[CHECK] = () =>
        Response.json(
          { type: 'about:blank', status: 422, code: 'signer-check-wrong', why },
          { status: 422 },
        );
      await record('Licence 12345678');
      expect(field().value).toBe('Licence 12345678');
      expect(document.activeElement).toBe(field());
      const [, reasonId] = field().getAttribute('aria-describedby')?.split(' ') ?? [];
      expect(document.getElementById(reasonId ?? '')?.textContent).toMatch(words);
      expect(missing()).toBe(true);
    });

    it.each<[string, Answer, RegExp]>([
      ['the server is unreachable', unreachable, /can't say whether the check was recorded/],
      ['a Request was sent', problem(409, 'pack-sent'), /was sent already/],
      ['it has ended', problem(409, 'pack-ended'), /has ended/],
      ['it is not there', problem(404, 'not-found'), /wasn't found in your practice/],
      ['the practice is suspended', problem(403, 'practice-suspended'), /is suspended/],
    ])('are not checked, and what was typed stays: %s', async (_, answer, words) => {
      answers[OPEN] = signedBy();
      await open('/requests/one');
      answers[CHECK] = answer;
      await record(SEEN);
      expect(reason()).toMatch(words);
      expect(field().value).toBe(SEEN);
    });

    /** Also when another Request with the same signature goes on, so that the server allows it. */
    it.each([
      ['CLOSED', 'NOT_SENT_IN_TIME', null],
      ['COMPLETE', null, null],
      ['CLOSED', 'NOT_SENT_IN_TIME', check(1)],
      ['COMPLETE', null, check(1)],
    ])('are only shown once the Request has ended: %s, %s', async (status, closedReason, done) => {
      answers[OPEN] = one({
        ...{ status, closedReason },
        signedForm: { ...SIGNED_FORM, ...UNCHECKED, check: done },
      });
      await open('/requests/one');
      expect(text()).toContain('Ada Invented');
      expect(missing()).toBe(false);
      expect(otherBoxes()).toEqual([]);
      expect(screen.queryByRole('button', { name: /check/ })).toBeNull();
    });

    it('are not corrected any more once something was sent', async () => {
      const sent = { check: check(1), canCheck: false };
      answers[OPEN] = signedBy(sent, []);
      const page = await open('/requests/one');
      expect(text()).toContain(SEEN);
      expect(screen.queryByRole('button', { name: 'Correct the check' })).toBeNull();
      page.unmount();
      answers[PACK] = () => Response.json(pack(sent));
      await open('/prepare/pack-of-one');
      expect(text()).toContain(SEEN);
      expect(screen.queryByRole('button', { name: 'Correct the check' })).toBeNull();
    });

    it('need no correction after all, and the focus stays there', async () => {
      answers[OPEN] = signedBy({ check: check(1) }, []);
      await open('/requests/one');
      expect(document.activeElement?.textContent).not.toBe('Correct the check');
      await press('Correct the check');
      fireEvent.change(field(), { target: { value: 'Something else' } });
      await press('Close without changing it');
      expect(otherBoxes()).toEqual([]);
      expect(document.activeElement?.textContent).toBe('Correct the check');
      expect(times(CHECK)).toBe(0);
      await press('Correct the check');
      expect(field().value).toBe(SEEN);
    });

    it.each([
      [true, 1],
      [false, 0],
    ])('have the name of the patient: %s', async (isNamedLikePatient, lines) => {
      answers[OPEN] = signedBy({ signer: { ...SIGNER, isNamedLikePatient } });
      await open('/requests/one');
      expect(
        screen.queryAllByText(
          "This is also the patient's name. Make sure that somebody else really signed.",
        ),
      ).toHaveLength(lines);
      // It holds nothing up.
      expect(field()).toBeTruthy();
    });

    it('lead to the sign-in when the session has ended', async () => {
      answers[OPEN] = signedBy();
      await open('/requests/one');
      answers[CHECK] = problem(401, 'not-signed-in');
      answers['GET session'] = signedOut;
      await record(SEEN);
      expect(heading()).toBe('Sign in');
      expect(text()).not.toContain('Ada');
    });

    describe.each([
      ['/requests/one', OPEN, (more: object) => signedBy(more, 'check' in more ? [] : undefined)],
      ['/prepare/pack-of-one', PACK, (more: object) => () => Response.json(pack(more))],
    ] as const)('and somebody else is first, at %s', (address, load, now) => {
      const OLD = /couldn't load what is recorded now/;
      const theirs = { check: check(1, 'Theirs', 'Lee Invented') };
      /** The colleague's words are there, but the page can't load them. */
      async function conflict() {
        answers[load] = now({});
        await open(address);
        answers[CHECK] = problem(409, 'signer-check-changed');
        answers[load] = unreachable;
        await record(SEEN);
      }

      it('their words appear, and the next try sends their version', async () => {
        answers[load] = now({});
        await open(address);
        answers[CHECK] = () => {
          answers[load] = now(theirs);
          return problem(409, 'signer-check-changed')();
        };
        await record(SEEN);
        expect(reason()).toMatch(/somebody else wrote something here meanwhile/);
        expect(reason()).not.toMatch(OLD);
        expect(text()).toContain('Theirs');
        expect(field().value).toBe(SEEN);
        answers[CHECK] = () => Response.json(check(2));
        await press('Record the check');
        expect(bodies(CHECK)[1]).toEqual({ version: 1, typedBy: EMAIL, seen: SEEN });
      });

      it('and the page says when it cannot load their words, and tries again', async () => {
        await conflict();
        expect(reason()).toMatch(OLD);
        expect(field().value).toBe(SEEN);
        // Still not.
        await press('Try again');
        expect(reason()).toMatch(OLD);
        answers[load] = now(theirs);
        // As a mouse or a key does it.
        screen.getByRole('button', { name: 'Try again' }).focus();
        await press('Try again');
        expect(reason()).not.toMatch(OLD);
        expect(text()).toContain('Theirs');
        expect(field().value).toBe(SEEN);
        expect(document.activeElement?.textContent).toMatch(/^Nothing was saved, because somebody/);
        expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
        answers[CHECK] = () => Response.json(check(2));
        await press('Record the check');
        expect(bodies(CHECK)[1]).toMatchObject({ version: 1 });
      });

      it('and no late answer replaces a newer one', async () => {
        await conflict();
        const arrived: ((answer: Response) => void)[] = [];
        answers[load] = () =>
          new Promise((resolve) => {
            arrived.push(resolve);
          });
        await press('Try again');
        answers[load] = now(theirs);
        // Whoever records again meanwhile asks anew.
        await press('Record the check');
        expect(text()).toContain('Theirs');
        arrived.forEach((answer) => {
          answer(now({})());
        });
        await pass(0);
        expect(text()).toContain('Theirs');
        expect(reason()).not.toMatch(OLD);
      });

      it('and nothing happens after the page is gone', async () => {
        await conflict();
        let arrive: (answer: Response) => void = () => undefined;
        answers[load] = () =>
          new Promise((resolve) => {
            arrive = resolve;
          });
        await press('Try again');
        await follow('All requests');
        const before = times('GET session');
        answers['GET session'] = signedOut;
        arrive(problem(401, 'not-signed-in')());
        await pass(0);
        expect(times('GET session')).toBe(before);
        expect(heading()).not.toBe('Sign in');
      });
    });

    it('stay as they are when an older answer about the appointment comes late', async () => {
      const APPOINTMENT = `POST practices/${PRACTICE}/signing-packs/pack-of-one/appointment`;
      answers[PACK] = () => Response.json(pack());
      await open('/prepare/pack-of-one');
      let arrive: (answer: Response) => void = () => undefined;
      answers[APPOINTMENT] = () =>
        new Promise((resolve) => {
          arrive = resolve;
        });
      await press('Save the appointment');
      answers[PACK] = () => Response.json(pack({ check: check(1) }));
      answers[CHECK] = () => Response.json(check(1));
      await record(SEEN);
      arrive(Response.json(pack({}, { version: 3 })));
      await pass(0);
      expect(text()).toContain(SEEN);
      expect(missing()).toBe(false);
      expect(screen.getByRole('button', { name: 'Correct the check' })).toBeTruthy();
    });

    it('stay checked when the page cannot ask again, and an older answer comes late', async () => {
      const APPOINTMENT = `POST practices/${PRACTICE}/signing-packs/pack-of-one/appointment`;
      answers[PACK] = () => Response.json(pack());
      await open('/prepare/pack-of-one');
      let arrive: (answer: Response) => void = () => undefined;
      answers[APPOINTMENT] = () =>
        new Promise((resolve) => {
          arrive = resolve;
        });
      await press('Save the appointment');
      answers[PACK] = unreachable;
      answers[CHECK] = () => Response.json(check(1));
      await record(SEEN);
      expect(missing()).toBe(false);
      arrive(Response.json(pack({}, { version: 3 })));
      await pass(0);
      expect(missing()).toBe(false);
      expect(text()).toContain(SEEN);
    });

    it('are checked from the form of the Requests too', async () => {
      answers[PACK] = () => Response.json(pack());
      await open('/prepare/pack-of-one');
      expect(missing()).toBe(true);
      expect(text()).toContain("The form is signed, so these details can't change any more.");
      answers[CHECK] = () => {
        answers[PACK] = () => Response.json(pack({ check: check(1) }));
        return Response.json(check(1));
      };
      await record(SEEN);
      expect(missing()).toBe(false);
      expect(text()).toContain(SEEN);
    });
  });

  describe('and the check of the patient', () => {
    const PACKS = `POST practices/${PRACTICE}/signing-packs/pack-of-one`;
    const RECORD = `${PACKS}/patient-check`;
    const WITHDRAW = `${PACKS}/patient-check/withdraw`;
    const FORM = `GET practices/${PRACTICE}/signing-packs/pack-of-one/form`;
    const HOW = 'How did you check the patient?';
    const WHERE = 'Where did you see the photo ID?';
    const KNOWN = 'Was this patient known to you before this request?';
    const GO = 'Record the check of the patient';
    const CHANGE = 'Change the check of the patient';
    const TAKE_BACK = 'Withdraw the check of the patient';
    const IN_PERSON = 'Photo ID seen in person';
    const NEEDED = 'The check that this person is the patient is missing.';
    const check = (version: number, more: object = {}) => ({
      ...{ version, state: 'RECORDED', kind: 'PHOTO_ID_IN_PERSON', by: 'Kim Invented' },
      at: '2026-12-23T13:30:00Z',
      ...more,
    });
    const signed = (more: object = {}) =>
      one({
        ...{ status: 'READY_TO_SEND', signedForm: SIGNED_FORM, canCheckPatient: true },
        ...{ missing: 'patientCheck' in more ? [] : ['PATIENT_CHECK'] },
        ...more,
      });
    const pack = (more: object = {}) => ({
      ...{ id: 'pack-of-one', version: 2, state: 'SIGNED', name: 'Zoë Invented' },
      ...{ dateOfBirth: '1961-04-03', someoneElseSigns: false, phone: '0491570006' },
      ...{ canCheckPatient: true, missing: ['PATIENT_CHECK'], signedForm: SIGNED_FORM },
      requests: [
        {
          ...{ id: 'one', reference: '7KQ-4TX', status: 'READY_TO_SEND' },
          oldPractice: ONE.oldPractice,
        },
      ],
      ...more,
    });
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;
    const pick = (label: string, value: string) =>
      fireEvent.change(screen.getByLabelText(label), { target: { value } });
    const seenInPerson = () => {
      pick(HOW, 'PHOTO_ID');
      pick(WHERE, 'PHOTO_ID_IN_PERSON');
    };
    const shown = () =>
      screen
        .getByRole('heading', { name: 'Check of the patient' })
        .parentElement?.textContent.replace(/\s/g, ' ') ?? '';

    beforeEach(() => {
      answers[OPEN] = signed();
      answers[FORM] = () =>
        Response.json({
          ...{ form: null, device: null, stage: 'NOT_OPEN', secondsLeft: null, correction: null },
        });
    });

    it.each([
      ['PHOTO_ID', WHERE, 'PHOTO_ID_IN_PERSON', { kind: 'PHOTO_ID_IN_PERSON' }],
      ['PHOTO_ID', WHERE, 'PHOTO_ID_ON_VIDEO_CALL', { kind: 'PHOTO_ID_ON_VIDEO_CALL' }],
      ['MATCHED', KNOWN, 'yes', { kind: 'MATCHED', knownBefore: true }],
    ])('is recorded: %s, %s %s', async (way, question, answer, sent) => {
      await open('/requests/one');
      expect(text()).toContain(NEEDED);
      expect(text()).toContain("Don't write the number of a document anywhere");
      pick(HOW, way);
      pick(question, answer);
      // There is no place for a number, a copy or free words.
      expect(otherBoxes()).toEqual([]);
      expect(document.querySelector('input[type="file"]')).toBeNull();
      answers[RECORD] = () => {
        answers[OPEN] = signed({ patientCheck: check(1, sent) });
        return Response.json(check(1, sent));
      };
      await press(GO);
      expect(bodies(RECORD)).toEqual([{ packVersion: 1, version: 0, recordedBy: EMAIL, ...sent }]);
      expect(text()).not.toContain(NEEDED);
      expect(document.activeElement?.textContent).toBe('The check of the patient is recorded.');
      expect(shown()).toContain(words.patientCheck.kind[sent.kind as 'MATCHED']);
      expect(shown()).toContain('24 December 2026, 12:30 am, Kim Invented');
      expect(has(GO)).toBe(false);
      expect(pages().size).toBe(1);
    });

    describe('who signed at home', () => {
      const AT_HOME = {
        signedForm: {
          ...{ ...SIGNED_FORM, device: 'EMAIL' },
          emailedTo: { address: 'signer@patient.example', at: '2026-12-23T13:30:00Z' },
        },
      };
      /** Beside the check and beside the Signed Form, so that Staff compare it. */
      const WHERE =
        'Emailed to signer@patient.example by somebody in your practice, 24 December 2026, 12:30';
      const placesOfWhere = () => text().replace(/\s/g, ' ').split(WHERE).length - 1;
      const waysOf = () =>
        [...screen.getByLabelText<HTMLSelectElement>(HOW).options].map((one) => one.value);
      beforeEach(() => {
        answers[OPEN] = signed(AT_HOME);
        answers[RECORD] = () => Response.json(check(1));
      });

      it('begins with whether they were known before, and then has both ways', async () => {
        await open('/requests/one');
        expect(placesOfWhere()).toBe(2);
        expect(text()).toContain('Never ask the patient to email a copy of their ID.');
        expect(screen.queryByLabelText(HOW)).toBeNull();
        pick(KNOWN, 'yes');
        expect(waysOf()).toEqual(['', 'PHOTO_ID', 'MATCHED']);
        pick(HOW, 'MATCHED');
        expect(screen.getAllByLabelText(KNOWN)).toHaveLength(1);
        expect(valueOf(KNOWN)).toBe('yes');
        await press(GO);
        expect(bodies(RECORD)).toEqual([
          { packVersion: 1, version: 0, recordedBy: EMAIL, kind: 'MATCHED', knownBefore: true },
        ]);
      });

      it('has only a photo ID for somebody new', async () => {
        await open('/requests/one');
        pick(KNOWN, 'yes');
        pick(HOW, 'MATCHED');
        // Another answer takes away what was chosen for the one before.
        pick(KNOWN, 'no');
        expect(waysOf()).toEqual(['', 'PHOTO_ID']);
        expect(valueOf(HOW)).toBe('');
        expect(text()).toContain("Then your own file isn't enough.");
        seenInPerson();
        await press(GO);
        expect(bodies(RECORD)).toEqual([
          { packVersion: 1, version: 0, recordedBy: EMAIL, kind: 'PHOTO_ID_IN_PERSON' },
        ]);
      });

      it('needs that answer before anything is sent', async () => {
        await open('/requests/one');
        await press(GO);
        expect(times(RECORD)).toBe(0);
        const field = screen.getByLabelText(KNOWN);
        expect(document.activeElement).toBe(field);
        expect(
          document.getElementById(field.getAttribute('aria-describedby') ?? '')?.textContent,
        ).toBe('Answer this question.');
      });

      it('is the same in the form of the Request', async () => {
        answers[`${PACKS}/open`] = () => Response.json(pack(AT_HOME));
        await open('/prepare/pack-of-one');
        expect(placesOfWhere()).toBe(2);
        expect(screen.queryByLabelText(HOW)).toBeNull();
        pick(KNOWN, 'no');
        expect(waysOf()).toEqual(['', 'PHOTO_ID']);
      });
    });

    it('cannot be recorded for somebody who was not known before', async () => {
      await open('/requests/one');
      pick(HOW, 'MATCHED');
      pick(KNOWN, 'no');
      expect(text()).toContain("Then your own file isn't enough. Ask to see a photo ID");
      expect(has(GO)).toBe(false);
      const form = screen.getByLabelText(HOW).closest('form');
      fireEvent.submit(form ?? document.body);
      await pass(0);
      expect(times(RECORD)).toBe(0);
      // The answer belonged to the other way.
      pick(HOW, 'PHOTO_ID');
      pick(HOW, 'MATCHED');
      expect(valueOf(KNOWN)).toBe('');
      expect(has(GO)).toBe(true);
    });

    it.each([
      ['', 'KIND_MISSING', HOW, 'Choose how you checked the patient.'],
      ['PHOTO_ID', 'KIND_MISSING', WHERE, 'Choose where you saw it.'],
      ['MATCHED', 'KNOWN_MISSING', KNOWN, 'Answer this question.'],
    ])('says which answer is missing: %s', async (way, why, label, problemText) => {
      await open('/requests/one');
      pick(HOW, way);
      answers[RECORD] = () =>
        Response.json(
          { type: 'about:blank', status: 422, code: 'patient-check-wrong', why },
          { status: 422 },
        );
      await press(GO);
      const field = screen.getByLabelText(label);
      expect(document.activeElement).toBe(field);
      expect(
        document.getElementById(field.getAttribute('aria-describedby') ?? '')?.textContent,
      ).toBe(problemText);
      expect(text()).toContain(NEEDED);
    });

    it.each<[string, Answer, string]>([
      ['nothing answers', unreachable, words.patientCheck.refused.failed],
      ['a Request was sent', problem(409, 'pack-sent'), words.patientCheck.refused['pack-sent']],
      ['it has ended', problem(409, 'pack-ended'), words.patientCheck.refused['pack-ended']],
      ['it is not there', problem(404, 'not-found'), words.patientCheck.refused['not-found']],
      [
        'the practice is suspended',
        problem(403, 'practice-suspended'),
        words.patientCheck.refused['practice-suspended'],
      ],
      [
        'it was recorded too often',
        () =>
          Response.json(
            {
              ...{ type: 'about:blank', status: 429, code: 'patient-check-limit' },
              nextAt: '2026-12-24T01:00:00Z',
            },
            { status: 429 },
          ),
        'the check of this patient was recorded too many times within 24 hours',
      ],
    ])('is not said to be recorded when %s', async (_, answer, said) => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = answer;
      await press(GO);
      expect(reason()).toContain(said);
      expect(text()).not.toContain('The check of the patient is recorded.');
      expect(text()).toContain(NEEDED);
    });

    it('is sent again after a lost answer, as it was', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = unreachable;
      await press(GO);
      expect(valueOf(WHERE)).toBe('PHOTO_ID_IN_PERSON');
      answers[RECORD] = () => Response.json(check(1));
      answers[OPEN] = signed({ patientCheck: check(1) });
      await press(GO);
      const [first, second] = bodies(RECORD);
      expect(second).toEqual(first);
      expect(reason()).toBe('');
      expect(shown()).toContain(IN_PERSON);
    });

    it('shows that it is recorded also when the page cannot ask again', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[OPEN] = unreachable;
      answers[RECORD] = () => Response.json(check(1));
      await press(GO);
      expect(text()).not.toContain(NEEDED);
      expect(shown()).toContain(IN_PERSON);
    });

    it('is never one for details that changed meanwhile', async () => {
      const CHANGED = { patient: 'Zoë Other', packVersion: 2 };
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = () => {
        answers[OPEN] = signed(CHANGED);
        return problem(409, 'pack-changed')();
      };
      await press(GO);
      expect(reason()).toBe(words.patientCheck.refused['pack-changed']);
      expect(text()).toContain('Zoë Other');
      // It must be compared and chosen again.
      expect(valueOf(HOW)).toBe('');
      expect(reason()).toContain("wasn't saved");
      expect(reason()).not.toContain('Nothing was saved');
      expect(bodies(RECORD)[0]).toMatchObject({ packVersion: 1 });
      seenInPerson();
      answers[RECORD] = () => Response.json(check(1));
      await press(GO);
      expect(bodies(RECORD)[1]).toMatchObject({ packVersion: 2 });
    });

    it('is for the details that were there at the first choice', async () => {
      const SIGNER_CHECK = `${PACKS}/signer-check`;
      const SIGNER = {
        ...{ name: 'Ada Invented', authority: 'PARENT', words: null, email: 'ada@home.example' },
        ...{ phone: null, isNamedLikePatient: false },
      };
      const byAda = (more: object) =>
        signed({ signedForm: { ...SIGNED_FORM, signer: SIGNER, canCheck: true }, ...more });
      answers[OPEN] = byAda({ missing: ['PATIENT_CHECK', 'SIGNER_CHECK'] });
      await open('/requests/one');
      expect(rows()).toEqual(expect.arrayContaining([NEEDED, words.missing.why.SIGNER_CHECK]));
      seenInPerson();
      // The page loads newer details because of something else.
      answers[OPEN] = byAda({ missing: ['PATIENT_CHECK'], patient: 'Zoë Other', packVersion: 2 });
      answers[SIGNER_CHECK] = () =>
        Response.json({ version: 1, seen: 'Licence', by: 'Kim', at: '2026-12-23T13:30:00Z' });
      type('What did you see?', 'Licence');
      await press('Record the check');
      expect(text()).toContain('Zoë Other');
      expect(text()).toContain(NEEDED);
      expect(text()).not.toContain(words.missing.why.SIGNER_CHECK);
      expect(valueOf(WHERE)).toBe('PHOTO_ID_IN_PERSON');
      answers[RECORD] = problem(409, 'pack-changed');
      await press(GO);
      expect(bodies(RECORD)[0]).toMatchObject({ packVersion: 1 });
    });

    it('shows what a colleague did first, and says when it cannot', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = problem(409, 'patient-check-changed');
      answers[OPEN] = unreachable;
      await press(GO);
      expect(reason()).toContain(words.patientCheck.refused['patient-check-changed']);
      expect(reason()).toContain(words.patientCheck.notLoaded);
      // They haven't seen the other one, so they choose again.
      expect(valueOf(HOW)).toBe('');
      answers[OPEN] = signed({ patientCheck: check(1, { kind: 'MATCHED', by: 'Lee Invented' }) });
      await press('Try again');
      expect(reason()).not.toContain(words.patientCheck.notLoaded);
      expect(shown()).toContain('Lee Invented');
      expect(text()).not.toContain(NEEDED);
      await press(CHANGE);
      seenInPerson();
      answers[RECORD] = () => {
        answers[OPEN] = signed({ patientCheck: check(2) });
        return Response.json(check(2));
      };
      await press(GO);
      expect(bodies(RECORD)[1]).toMatchObject({ version: 1 });
      expect(shown()).toContain(IN_PERSON);
    });

    it('is changed, or kept after all', async () => {
      answers[OPEN] = signed({ patientCheck: check(1) });
      await open('/requests/one');
      await press(CHANGE);
      expect(document.activeElement).toBe(screen.getByLabelText(HOW));
      pick(HOW, 'MATCHED');
      await press('Keep the check as it is');
      expect(document.activeElement?.textContent).toBe(CHANGE);
      expect(times(RECORD)).toBe(0);
      await press(CHANGE);
      expect(valueOf(HOW)).toBe('');
      pick(HOW, 'MATCHED');
      pick(KNOWN, 'yes');
      answers[RECORD] = () => {
        answers[OPEN] = signed({ patientCheck: check(2, { kind: 'MATCHED' }) });
        return Response.json(check(2, { kind: 'MATCHED' }));
      };
      await press(GO);
      expect(bodies(RECORD)[0]).toMatchObject({ version: 1, kind: 'MATCHED', knownBefore: true });
      expect(shown()).toContain(words.patientCheck.kind.MATCHED);
    });

    it('is asked for again when it is kept after a lost answer', async () => {
      answers[OPEN] = signed({ patientCheck: check(1) });
      await open('/requests/one');
      await press(CHANGE);
      pick(HOW, 'MATCHED');
      pick(KNOWN, 'yes');
      answers[RECORD] = unreachable;
      await press(GO);
      answers[OPEN] = signed({ patientCheck: check(2, { kind: 'MATCHED' }) });
      await press('Keep the check as it is');
      expect(shown()).toContain(words.patientCheck.kind.MATCHED);
    });

    it('is withdrawn, and then missing again', async () => {
      const gone = check(2, { state: 'WITHDRAWN' });
      answers[OPEN] = signed({ patientCheck: check(1) });
      await open('/requests/one');
      expect(text()).not.toContain(NEEDED);
      answers[WITHDRAW] = unreachable;
      await press(TAKE_BACK);
      expect(reason()).toBe(words.patientCheck.refused.failed);
      expect(shown()).toContain(IN_PERSON);
      answers[WITHDRAW] = () => {
        answers[OPEN] = signed({ patientCheck: gone, missing: ['PATIENT_CHECK'] });
        return Response.json(gone);
      };
      await press(TAKE_BACK);
      expect(bodies(WITHDRAW)).toEqual([
        { version: 1, withdrawnBy: EMAIL },
        { version: 1, withdrawnBy: EMAIL },
      ]);
      expect(document.activeElement?.textContent).toBe(words.patientCheck.withdrawn);
      expect(text()).toContain(words.patientCheck.ended.WITHDRAWN);
      expect(text()).toContain(NEEDED);
      expect(shown()).not.toContain(IN_PERSON);
      expect(has(GO)).toBe(true);
    });

    it('ended with the details, and says so', async () => {
      answers[OPEN] = signed({
        ...{ patientCheck: check(2, { state: 'DETAILS_CHANGED' }), missing: ['PATIENT_CHECK'] },
      });
      await open('/requests/one');
      expect(text()).toContain(words.patientCheck.ended.DETAILS_CHANGED);
      expect(text()).toContain(NEEDED);
      seenInPerson();
      answers[RECORD] = () => Response.json(check(3));
      await press(GO);
      expect(bodies(RECORD)[0]).toMatchObject({ version: 2 });
    });

    it.each([
      ['SENT', { patientCheck: check(1), canCheckPatient: false }],
      ['CLOSED', { patientCheck: check(1), closedReason: 'CLOSED_BY_STAFF' }],
      ['COMPLETE', { patientCheck: check(1) }],
    ])('is only shown when the Request is %s', async (status, more) => {
      answers[OPEN] = signed({ status, ...more });
      await open('/requests/one');
      expect(shown()).toContain(IN_PERSON);
      expect(has(CHANGE) || has(TAKE_BACK) || has(GO)).toBe(false);
    });

    it('is recommended before the code is shown, and holds nothing up', async () => {
      const waiting = { status: 'WAITING_FOR_SIGNATURE', signedForm: undefined };
      answers[OPEN] = signed(waiting);
      await open('/requests/one');
      expect(text()).toContain(words.patientCheck.reminder);
      expect(words.patientCheck.reminder).toMatch(
        /photo ID.* own file.* also when somebody else signs/,
      );
      expect(text()).not.toContain(words.missing.start);
      for (const name of ['Practice tablet', 'Personal phone']) {
        expect(screen.getByRole('button', { name }).getAttribute('aria-disabled')).toBe('false');
      }
      seenInPerson();
      answers[RECORD] = () => {
        answers[OPEN] = signed({ ...waiting, patientCheck: check(1) });
        return Response.json(check(1));
      };
      await press(GO);
      expect(text()).not.toContain(words.patientCheck.reminder);
    });

    it('leads to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = problem(401, 'not-signed-in');
      answers['GET session'] = signedOut;
      await press(GO);
      expect(heading()).toBe('Sign in');
      expect(text()).not.toContain('Zoë');
    });

    it('is recorded from the form too, and no late answer takes it away', async () => {
      const APPOINTMENT = `${PACKS}/appointment`;
      answers[`${PACKS}/open`] = () => Response.json(pack());
      await open('/prepare/pack-of-one');
      expect(text()).toContain(NEEDED);
      let arrive: (answer: Response) => void = () => undefined;
      answers[APPOINTMENT] = () =>
        new Promise((resolve) => {
          arrive = resolve;
        });
      await press('Save the appointment');
      seenInPerson();
      answers[RECORD] = () => Response.json(check(1));
      answers[`${PACKS}/open`] = () => Response.json(pack({ patientCheck: check(1), missing: [] }));
      await press(GO);
      expect(bodies(RECORD)[0]).toMatchObject({ packVersion: 2 });
      expect(text()).not.toContain(NEEDED);
      arrive(Response.json(pack({ version: 3 })));
      await pass(0);
      expect(text()).not.toContain(NEEDED);
      expect(shown()).toContain(IN_PERSON);
    });

    /** Opens the form page, and gives what a saved appointment answers. */
    async function openForm(now: object) {
      answers[`${PACKS}/open`] = () => Response.json(pack(now));
      await open('/prepare/pack-of-one');
      return async (then: object) => {
        answers[`${PACKS}/appointment`] = () => Response.json(pack(then));
        await press('Save the appointment');
      };
    }

    it('keeps what was chosen after another appointment', async () => {
      const saveAppointment = await openForm({});
      seenInPerson();
      await saveAppointment({ version: 3 });
      expect(valueOf(WHERE)).toBe('PHOTO_ID_IN_PERSON');
      answers[RECORD] = () => Response.json(check(1));
      await press(GO);
      expect(bodies(RECORD)).toEqual([expect.objectContaining({ packVersion: 3, version: 0 })]);
    });

    it('keeps what was chosen when a colleague changed something else', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = () => {
        answers[OPEN] = signed({ packVersion: 2, phone: '0491570157' });
        return problem(409, 'pack-changed')();
      };
      await press(GO);
      expect(reason()).toBe(words.patientCheck.refused['pack-changed']);
      expect(valueOf(WHERE)).toBe('PHOTO_ID_IN_PERSON');
      answers[RECORD] = () => Response.json(check(1));
      await press(GO);
      expect(bodies(RECORD)[1]).toMatchObject({ packVersion: 2 });
    });

    it('never takes the place of a newer one that nobody has looked at', async () => {
      const saveAppointment = await openForm({ patientCheck: check(1), missing: [] });
      await press(CHANGE);
      pick(HOW, 'MATCHED');
      // A colleague's check arrives with something else.
      const theirs = check(2, { by: 'Lee Invented' });
      await saveAppointment({ version: 3, patientCheck: theirs, missing: [] });
      expect(shown()).toContain('Lee Invented');
      pick(KNOWN, 'yes');
      answers[RECORD] = problem(409, 'patient-check-changed');
      answers[`${PACKS}/open`] = () =>
        Response.json(pack({ version: 3, patientCheck: theirs, missing: [] }));
      await press(GO);
      expect(bodies(RECORD)[0]).toMatchObject({ version: 1 });
      expect(screen.queryByLabelText(HOW)).toBeNull();
      expect(reason()).toBe(words.patientCheck.refused['patient-check-changed']);
      // The newest one is what the next press is about.
      answers[WITHDRAW] = () => Response.json(check(3, { state: 'WITHDRAWN' }));
      await press(TAKE_BACK);
      expect(bodies(WITHDRAW)[0]).toMatchObject({ version: 2 });
    });

    it.each(['/requests/one', '/prepare/pack-of-one'])(
      'still says why it was refused when nothing can be checked any more, at %s',
      async (address) => {
        answers[`${PACKS}/open`] = () => Response.json(pack());
        await open(address);
        seenInPerson();
        answers[RECORD] = () => {
          const ended = { canCheckPatient: false, missing: ['PATIENT_CHECK'] };
          answers[OPEN] = signed({ status: 'CLOSED', ...ended });
          answers[`${PACKS}/open`] = () => Response.json(pack({ state: 'ENDED', ...ended }));
          return problem(409, 'pack-ended')();
        };
        await press(GO);
        expect(reason()).toContain(words.patientCheck.refused['pack-ended']);
        expect(has(GO)).toBe(false);
        // Nothing can be sent, so nothing is missing for it.
        expect(text()).not.toContain(words.missing.start);
        expect(text()).not.toContain(NEEDED);
      },
    );

    it.each(['DETAILS_CHANGED', 'NOT_BELIEVED'] as const)(
      'asks for nothing when it ended and none can be recorded: %s',
      async (state) => {
        answers[OPEN] = signed({
          ...{ status: 'CLOSED', canCheckPatient: false, notBelieved: state === 'NOT_BELIEVED' },
          patientCheck: check(2, { state }),
        });
        await open('/requests/one');
        expect(text()).toContain(words.patientCheck.ended[state]);
        expect(text()).not.toContain(words.patientCheck.afterwards[state]);
        expect(text()).not.toContain(words.patientCheck.notBelieved);
      },
    );

    describe.each(['/requests/one', '/prepare/pack-of-one'])('of somebody, at %s', (address) => {
      const load = (more: object) => {
        answers[OPEN] = signed({ missing: ['PATIENT_CHECK'], ...more });
        answers[`${PACKS}/open`] = () => Response.json(pack(more));
      };

      it('who is not believed ended, and says it once', async () => {
        load({ notBelieved: true, patientCheck: check(2, { state: 'NOT_BELIEVED' }) });
        await open(address);
        expect(shown()).toContain(words.patientCheck.ended.NOT_BELIEVED);
        expect(shown()).toContain(words.patientCheck.afterwards.NOT_BELIEVED);
        expect(shown()).not.toContain(words.patientCheck.notBelieved);
        expect(text()).toContain(NEEDED);
        seenInPerson();
        answers[RECORD] = () => {
          load({ notBelieved: true, patientCheck: check(3), missing: [] });
          return Response.json(check(3));
        };
        await press(GO);
        expect(bodies(RECORD)[0]).toMatchObject({ version: 2 });
        expect(shown()).not.toMatch(/believe/);
      });

      it.each([undefined, check(4, { state: 'WITHDRAWN' })])(
        'who was not believed warns before one is recorded, and does not block',
        async (patientCheck) => {
          load({ notBelieved: true, ...(patientCheck && { patientCheck }) });
          await open(address);
          expect(shown()).toContain(words.patientCheck.notBelieved);
          expect(has(GO)).toBe(true);
        },
      );
    });

    it('is chosen again when somebody is not believed meanwhile', async () => {
      await open('/requests/one');
      seenInPerson();
      answers[RECORD] = () => {
        answers[OPEN] = signed({ packVersion: 2, notBelieved: true });
        return problem(409, 'pack-changed')();
      };
      await press(GO);
      expect(shown()).toContain(words.patientCheck.notBelieved);
      expect(valueOf(HOW)).toBe('');
    });

    it('says before the closing what becomes of the others', async () => {
      answers[OPEN] = signed({ stop: stoppable(2, 30) });
      await open('/requests/one');
      await press('Close it for another reason');
      expect(text()).toContain('They go on unchanged.');
      pick('Reason', 'NOT_BELIEVED');
      expect(text()).not.toContain('go on unchanged');
      expect(text()).toContain(
        'They stay open, but nothing new is sent for them until somebody checks the patient again. If one was sent already, its link goes on working.',
      );
      pick('Reason', 'NOT_NEEDED');
      expect(text()).toContain('They go on unchanged.');
      expect(text()).not.toContain('checks the patient again');
    });

    it('can end with somebody who is not believed', async () => {
      const CLOSE = `POST practices/${PRACTICE}/requests/one/close`;
      answers[OPEN] = signed({ stop: stoppable(0, 30) });
      await open('/requests/one');
      expect(text()).toContain(words.patientCheck.differsSigned);
      await press('Close it for another reason');
      pick('Reason', 'NOT_BELIEVED');
      answers[CLOSE] = nothing;
      await press('Close this Request');
      expect(bodies(CLOSE)[0]).toMatchObject({ status: 'READY_TO_SEND', choice: 'NOT_BELIEVED' });
    });
  });

  describe('and their end', () => {
    const WITHDRAW = `POST practices/${PRACTICE}/requests/one/withdraw`;
    const CLOSE = `POST practices/${PRACTICE}/requests/one/close`;
    const FORM = `GET practices/${PRACTICE}/signing-packs/pack-of-one/form`;
    const ASK = 'Withdraw it, because the patient changed their mind';
    const NOW = 'Withdraw this Request';
    const waiting = one({
      status: 'WAITING_FOR_SIGNATURE',
      stop: stoppable(0, 30, { telling: 'NOBODY' }),
    });
    const ended = one({ status: 'CLOSED', closedReason: 'WITHDRAWN' });
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;

    beforeEach(() => {
      answers[OPEN] = waiting;
      answers[FORM] = () =>
        Response.json({
          ...{ form: null, device: null, stage: 'NOT_OPEN', secondsLeft: null, correction: null },
        });
    });

    async function withdraw(answer: Answer, then: Answer = answers[OPEN] ?? waiting) {
      await open('/requests/one');
      await press(ASK);
      answers[WITHDRAW] = answer;
      answers[OPEN] = then;
      await press(NOW);
    }

    it.each([
      ['had ended', 'request-ended', ended, 'this Request had ended already', 'withdrawn'],
      ['had arrived', 'request-received', one({ status: 'RECEIVED' }), 'have arrived', 'Received'],
    ])('change nothing when it %s meanwhile', async (_, code, then, words, shown) => {
      await withdraw(problem(409, code), then);
      expect(bodies(WITHDRAW)).toEqual([
        {
          ...{ status: 'WAITING_FOR_SIGNATURE', since: ONE.since },
          ...{ telling: 'NOBODY', pressedBy: EMAIL },
        },
      ]);
      expect(reason()).toContain('Nothing was changed');
      expect(reason()).toContain(words);
      expect(text()).toContain(shown);
      expect(has(ASK)).toBe(false);
      expect(has(NOW)).toBe(false);
    });

    it('ask again about one that changed meanwhile, with what was typed', async () => {
      await open('/requests/one');
      await press('Close it for another reason');
      fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'OTHER' } });
      type('What is the reason?', 'Moved to an island');
      answers[CLOSE] = problem(409, 'request-changed');
      answers[OPEN] = one({
        status: 'READY_TO_SEND',
        stop: stoppable(0, 30, { telling: 'NOBODY' }),
      });
      await press('Close this Request');
      expect(reason()).toContain('something happened to this Request meanwhile');
      expect(text()).toContain('Ready to send');
      await press('Close it for another reason');
      expect(reason()).toBe('');
      expect(valueOf('What is the reason?')).toBe('Moved to an island');
      expect(text()).toContain('This Request is signed, so it stays');
      answers[CLOSE] = nothing;
      await press('Close this Request');
      expect(bodies(CLOSE).at(-1)).toEqual({
        ...{ status: 'READY_TO_SEND', since: ONE.since, telling: 'NOBODY', pressedBy: EMAIL },
        ...{ choice: 'OTHER', note: 'Moved to an island' },
      });
    });

    it('show only that the practice is suspended', async () => {
      const suspended = problem(403, 'practice-suspended');
      await withdraw(suspended, suspended);
      expect(reason()).toBe(words.requests['practice-suspended']);
      expect(has(ASK)).toBe(false);
    });

    it.each([
      ['it takes too long', problem(503, 'temporarily-unavailable'), 'it took too long'],
      ['nothing answers', unreachable, "We can't say whether the Request has ended"],
    ])('can be tried again when %s', async (_, answer, words) => {
      await withdraw(answer);
      expect(reason()).toContain(words);
      expect(screen.getByRole('heading', { name: 'Withdraw this Request?' })).toBeTruthy();
      expect(times(OPEN)).toBe(2);
      answers[WITHDRAW] = nothing;
      answers[OPEN] = ended;
      await press(NOW);
      expect(reason()).toBe('');
      expect(text()).toContain('The Request is withdrawn.');
      expect(text()).toContain('Closed: the permission was withdrawn');
      expect(has(ASK)).toBe(false);
    });

    it('lead to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      await press(ASK);
      answers[WITHDRAW] = signedOut;
      answers['GET session'] = signedOut;
      await press(NOW);
      expect(heading()).toBe('Sign in');
      expect(text()).not.toContain('Zoë');
    });

    // After sending (Story 3.8)

    const said = words.stop;
    const NAME = 'Harbour Medical';
    const fill = (template: string) =>
      template.replaceAll('{{name}}', NAME).replaceAll('{{phone}}', '(02) 5550 1234');
    const sentOne = (more: object = {}) => one({ status: 'OPENED', stop: stoppable(0), ...more });
    const OTHERS = [
      { id: 'two', reference: '222-333', status: 'SENT', oldPractice: 'Hill Clinic' },
      { id: 'three', reference: '333-444', status: 'INVENTED', oldPractice: 'Lake Clinic' },
    ];

    it('names whom it is about before anything ends', async () => {
      await open('/requests/one');
      await press(ASK);
      expect(text()).toContain(`${ONE.patient}, ${NAME}, ${ONE.reference}`);
      // Nothing of it was sent, so nothing is said about the Old Practice.
      expect(text()).not.toContain('stops working');
      expect(text()).not.toContain('by email that');
    });

    it.each(['SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED'])(
      'says before the end what it does and what nobody can call back: %s',
      async (status) => {
        answers[OPEN] = sentOne({ status, sentOthers: OTHERS });
        await open('/requests/one');
        expect(text()).toContain(said.helpSent);
        await press(ASK);
        const isChecked = status === 'BEING_CHECKED';
        for (const words of [said.linkStops, said.telling.EMAIL]) {
          expect(text()).toContain(fill(words));
        }
        // What arrived and wasn't released goes, so nothing says that all of it stays.
        expect(text().includes(fill(said.notBack))).toBe(!isChecked);
        expect(text().includes(said.stays)).toBe(!isChecked);
        expect(text().includes(fill(said.notBackChecked))).toBe(isChecked);
        // The first half of what stands there otherwise.
        expect(text()).toContain(said.staysChecked);
        expect(text()).toContain(said.noUndoSigned);
        const link = screen.getByRole('link', { name: /^222-333, Hill Clinic: Sent/ });
        expect(link.getAttribute('href')).toBe('/requests/two');
        expect(link.getAttribute('target')).toBe('_blank');
        expect(text()).toContain('333-444, Lake Clinic: Another status');
        answers[WITHDRAW] = nothing;
        answers[OPEN] = one({
          ...{ status: 'CLOSED', closedReason: 'WITHDRAWN', told: 'WAITING', sentOthers: OTHERS },
        });
        await press(NOW);
        expect(bodies(WITHDRAW)).toEqual([
          { status, since: ONE.since, telling: 'EMAIL', pressedBy: EMAIL },
        ]);
        expect(document.activeElement?.textContent).toBe(said.doneSent.withdraw);
        expect(text()).toContain(fill(said.told.WAITING));
        expect(screen.getByRole('link', { name: /^222-333/ })).toBeTruthy();
      },
    );

    const NO_EMAIL = [
      ...(['PHONE', 'PHONE_UNSURE', 'PHONE_EARLIER', 'PHONE_NOT_TOLD', 'NOBODY'] as const),
    ];
    it.each(NO_EMAIL)('says that no email leaves: %s', async (telling) => {
      answers[OPEN] = sentOne({ stop: stoppable(0, 30, { telling }) });
      await open('/requests/one');
      await press('Close it for another reason');
      expect(text()).toContain(fill(said.telling[telling]));
      expect(text()).not.toContain(fill(said.telling.EMAIL));
      expect(text().includes(fill(said.notBack))).toBe(telling !== 'NOBODY');
      // The server compares it with what is true now.
      answers[CLOSE] = nothing;
      await press('Close this Request');
      expect(bodies(CLOSE)).toMatchObject([{ telling }]);
    });

    it('says after an older page that files which had arrived are deleted', async () => {
      answers[OPEN] = sentOne();
      await open('/requests/one');
      await press(ASK);
      expect(text()).toContain(fill(said.notBack));
      answers[WITHDRAW] = nothing;
      answers[OPEN] = one({ status: 'CLOSED', closedReason: 'WITHDRAWN', filesDeleted: true });
      await press(NOW);
      expect(text()).toContain(said.filesDeleted);
    });

    it('say that the link of a refused one has stopped already', async () => {
      answers[OPEN] = sentOne({ status: 'REFUSED' });
      await open('/requests/one');
      expect(text()).toContain(said.helpRefused);
      await press(ASK);
      expect(text()).toContain(fill(said.linkStopped));
      expect(text()).not.toContain(fill(said.linkStops));
      expect(text()).toContain(fill(said.telling.EMAIL));
    });

    it('offer only to close what nobody can withdraw', async () => {
      answers[OPEN] = sentOne({
        ...{ status: 'NOT_COLLECTED', stop: stoppable(0, 30, { canWithdraw: false }) },
      });
      await open('/requests/one');
      expect(has(ASK)).toBe(false);
      expect(has('Close it for another reason')).toBe(true);
    });

    it.each(['EMAILED', 'NOT_TOLD', 'UNSURE'] as const)(
      'still say later whether the Old Practice knows: %s',
      async (told) => {
        answers[OPEN] = one({ status: 'CLOSED', closedReason: 'CLOSED_BY_STAFF', told });
        await open('/requests/one');
        const sentence = screen.getByText(fill(said.told[told]));
        expect(sentence.classList.contains('font-semibold')).toBe(told !== 'EMAILED');
        expect(text()).not.toContain(said.filesDeleted);
        expect(text()).not.toContain(said.title);
      },
    );

    it('say nothing about it for one that ended in another way', async () => {
      answers[OPEN] = one({ status: 'COMPLETE', sentOthers: OTHERS });
      await open('/requests/one');
      expect(text()).not.toContain(said.sentOthers);
    });

    it('stay on the page when it cannot be loaded again', async () => {
      await withdraw(nothing, unreachable);
      const OLD = "This page couldn't load the Request again";
      expect(text()).toContain('The Request is withdrawn.');
      expect(reason()).toContain(OLD);
      expect(has(ASK)).toBe(false);
      await press('Try again');
      expect(reason()).toContain(OLD);
      answers[OPEN] = ended;
      await press('Try again');
      expect(reason()).toBe('');
      expect(has('Try again')).toBe(false);
      expect(text()).toContain('Closed: the permission was withdrawn');
      expect(times(WITHDRAW)).toBe(1);
    });
  });

  describe('and their sending', () => {
    const REQUEST = `POST practices/${PRACTICE}/requests/one`;
    const SEND = `${REQUEST}/send`;
    const UNDO = `${REQUEST}/undo`;
    const GO = 'Send the Request';
    const ADDRESS = 'records@harbour.example';
    const said = words.sending;
    const ready = (sending: object = {}, more: object = {}) =>
      one({
        ...{ status: 'READY_TO_SEND', signedForm: SIGNED_FORM },
        sending: {
          ...{ version: 0, address: ADDRESS, urgent: false, missing: [], others: [] },
          ...sending,
        },
        ...more,
      });
    const leaving = (millisecondsLeft: number, more: object = {}) =>
      ready({
        ...{ version: 1, pending: { by: 'Kim Invented', address: ADDRESS, millisecondsLeft } },
        ...more,
      });
    const gone = (emailState = 'NOT_SENT', more: object = {}) =>
      one({
        ...{ status: 'SENT', signedForm: SIGNED_FORM },
        sent: { address: ADDRESS, urgent: false, emailState, earlier: [] },
        ...more,
      });
    const focused = () => document.activeElement?.textContent;
    const button = (name: string) => screen.queryByRole('button', { name });
    const REQUEST_ENTRY = {
      ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
      ...{ phone: '0255501234', listing: 'https://a.example/', emailState: 'NOT_CONFIRMED' },
    };

    beforeEach(() => {
      answers[OPEN] = ready();
      answers[SEND] = () => {
        answers[OPEN] = leaving(10_000);
        return nothing();
      };
      answers[UNDO] = () => {
        answers[OPEN] = ready({ version: 2 });
        return nothing();
      };
    });

    it('say to whom it goes, and count the seconds until it has left', async () => {
      await open('/requests/one');
      expect(text()).toContain('Goes toHarbour Medical, Nowra, NSW');
      expect(text()).toContain(ADDRESS);
      expect(text()).toContain('It says nothing about the patient.');
      fireEvent.click(screen.getByRole('checkbox', { name: 'Mark it as urgent' }));
      screen.getByRole('button', { name: GO }).focus();
      await press(GO);
      expect(bodies(SEND)).toEqual([
        { pressedBy: EMAIL, address: ADDRESS, urgent: true, version: 0 },
      ]);
      expect(text()).toContain(said.pending);
      expect(text()).toContain('10 seconds left');
      // Nobody hears every second, and pressing the same key again doesn't undo it.
      expect(screen.getByText('10 seconds left').getAttribute('aria-hidden')).toBe('true');
      expect(focused()).toBe('Sending');
      expect(button(GO)).toBeNull();
      await pass(9_100);
      expect(text()).toContain('1 second left');
      const before = times(OPEN);
      screen.getByRole('button', { name: 'Undo' }).focus();
      answers[OPEN] = leaving(0);
      await pass(1_000);
      expect(text()).toContain('It is leaving now');
      await pass(2_000);
      expect(times(OPEN)).toBe(before + 1);
      expect(focused()).toBe('Undo');
      answers[OPEN] = gone();
      await pass(2_000);
      expect(text()).toContain('The Request is sent.');
      expect(text()).toContain('About to leave');
      expect(focused()).toBe('Sending');
      expect(button('Undo')).toBeNull();
      answers[OPEN] = gone('SENT');
      await pass(2_000);
      expect(text()).toContain('Has left');
      const after = times(OPEN);
      await pass(60_000);
      expect(times(OPEN)).toBe(after);
      expect(pages().size).toBe(1);
    });

    it('leave the focus where somebody is', async () => {
      answers[OPEN] = leaving(1_000);
      await open('/requests/one');
      const elsewhere = screen.getByRole('link', { name: 'All requests' });
      elsewhere.focus();
      answers[OPEN] = gone('DELIVERED');
      await pass(1_000);
      await pass(2_000);
      expect(text()).toContain('Delivered');
      expect(document.activeElement).toBe(elsewhere);
    });

    it('ask at once when the computer slept', async () => {
      answers[OPEN] = leaving(60_000);
      await open('/requests/one');
      const before = times(OPEN);
      // The other clock of the browser stands still meanwhile.
      vi.setSystemTime(Date.now() + 3_600_000);
      answers[OPEN] = never;
      await pass(200);
      expect(times(OPEN)).toBe(before + 1);
      expect(text()).toContain(said.leaving);
      expect(text()).not.toContain('seconds left');
    });

    it.each(['visibilitychange', 'pageshow'])('ask at once on %s', async (event) => {
      answers[OPEN] = leaving(9_000);
      await open('/requests/one');
      const before = times(OPEN);
      answers[OPEN] = gone('SENT');
      fireEvent(event === 'pageshow' ? window : document, new Event(event));
      await pass(0);
      expect(times(OPEN)).toBe(before + 1);
      expect(text()).toContain('The Request is sent.');
      // Nothing can be undone any more, so nothing asks.
      fireEvent(document, new Event('visibilitychange'));
      expect(times(OPEN)).toBe(before + 1);
    });

    it('say that nothing was sent when a colleague ended the Request', async () => {
      answers[OPEN] = leaving(1_000);
      await open('/requests/one');
      screen.getByRole('button', { name: 'Undo' }).focus();
      answers[OPEN] = one({ status: 'CLOSED', signedForm: SIGNED_FORM });
      await pass(1_000);
      await pass(2_000);
      expect(text()).toContain(said.done.ended);
      expect(focused()).toBe('Sending');
      expect(button('Undo')).toBeNull();
      cleanup();
      await open('/requests/one');
      expect(text()).not.toContain(said.done.ended);
    });

    it.each(['PROPOSED', 'REPLACED', 'CONFIRMED_AGAIN', 'STOPPED'] as const)(
      'say what became of the address, never who wanted it: %s',
      async (addressNews) => {
        const sent = { address: ADDRESS, urgent: false, emailState: 'DELIVERED', earlier: [] };
        answers[OPEN] = gone('DELIVERED', { sent: { ...sent, addressNews } });
        await open('/requests/one');
        expect(text()).toContain(words.addressNews[addressNews]);
        expect(text().includes('Phone the Old Practice: (02) 5550 1234.')).toBe(
          addressNews === 'STOPPED',
        );
        cleanup();
        answers[OPEN] = gone('DELIVERED');
        await open('/requests/one');
        expect(text()).not.toContain(words.addressNews[addressNews]);
      },
    );

    describe('reminders', () => {
      const its = words.sending.reminders;
      const reminded = (reminders: object | undefined, more: object = {}) =>
        gone('DELIVERED', {
          sent: {
            ...{ address: ADDRESS, urgent: false, emailState: 'DELIVERED', earlier: [] },
            ...{ reminders, ...more },
          },
        });

      it('say how many were sent, the last one, and the day of the next one', async () => {
        answers[OPEN] = reminded({
          ...{ sent: 2, most: 4, lastAt: '2027-01-04T22:05:00Z', nextOn: '2027-01-11' },
        });
        await open('/requests/one');
        expect(text()).toContain('Reminders sent2 of 4');
        expect(text()).toMatch(/Last reminder made.*January 2027/);
        expect(text()).toContain(
          'The next reminder is due on the morning of Monday, 11 January 2027, at the Old Practice.',
        );
      });

      it('say nothing about a last one that never was, or where none can come', async () => {
        answers[OPEN] = reminded({ sent: 0, most: 4, nextOn: '2027-01-11' });
        await open('/requests/one');
        expect(text()).toContain('Reminders sent0 of 4');
        expect(text()).not.toContain(its.last);
        cleanup();
        answers[OPEN] = reminded(undefined);
        await open('/requests/one');
        expect(text()).toContain(ADDRESS);
        expect(text()).not.toContain(its.sent);
      });

      it.each(Object.keys(its.why) as (keyof typeof its.why)[])(
        'say why none comes: %s',
        async (why) => {
          const nextOn = why === 'LAST_SENT' ? '2027-01-25' : undefined;
          answers[OPEN] = reminded({ sent: 4, most: 4, nextOn, why });
          await open('/requests/one');
          expect(text()).toContain(
            its.why[why]
              .replace('{{day}}', 'Monday, 25 January 2027')
              .replace('{{phone}}', '(02) 5550 1234'),
          );
          expect(text()).not.toContain('{{');
          expect(text()).not.toContain('The next reminder');
        },
      );

      it('say only the number when the practice wants fewer now, or none', async () => {
        for (const [sent, most] of [
          [2, 1],
          [0, 0],
        ]) {
          answers[OPEN] = reminded({ sent, most, why: 'NONE_WANTED' });
          await open('/requests/one');
          expect(text()).toContain(`Reminders sent${String(sent)}`);
          expect(text()).not.toContain(`${String(sent)} of `);
          cleanup();
        }
      });

      it('say nothing about a reason that this page does not know yet', async () => {
        answers[OPEN] = reminded({ sent: 1, most: 4, nextOn: '2027-01-11', why: 'NEW_ONE' });
        await open('/requests/one');
        expect(text()).toContain('Reminders sent1 of 4');
        expect(text()).not.toMatch(/NEW_ONE|next reminder/);
      });

      it('are in the History, each with its number', async () => {
        answers[OPEN] = gone('DELIVERED', {
          history: [
            entry('6', { event: 'ANSWER_TIME_OVER' }),
            entry('5', { event: 'REMINDER_UNCLEAR' }),
            entry('4', { event: 'REMINDERS_RAN_OUT' }),
            entry('3', { event: 'REMINDER_NEVER_LEFT' }),
            entry('2', { event: 'REMINDER_MADE', reminder: 2 }),
            entry('1', { event: 'REMINDER_MADE' }),
          ],
        });
        await open('/requests/one');
        for (const event of [
          'ANSWER_TIME_OVER',
          'REMINDER_UNCLEAR',
          'REMINDERS_RAN_OUT',
          'REMINDER_NEVER_LEFT',
          'REMINDER_MADE',
        ] as const) {
          expect(text()).toContain(words.history.event[event]);
        }
        expect(text()).toContain('This is reminder 2 since the Request was sent.');
      });

      it.each([
        ['REMINDER_NEVER_LEFT', false, "Reminder 3 never left, so it doesn't count."],
        ['REMINDER_UNCLEAR', false, 'Nobody knows whether reminder 3 arrived. It counts.'],
        ['SENT_EMAIL_CAME_BACK', false, 'Reminder 3 to the Old Practice came back.'],
        ['SENT_EMAIL_MARKED_AS_SPAM', false, 'Reminder 3 to the Old Practice was marked as spam.'],
        [
          'SENT_EMAIL_CAME_BACK',
          true,
          'Reminder 3 of an earlier sending came back. The Request was sent again since then.',
        ],
        [
          'SENT_EMAIL_MARKED_AS_SPAM',
          true,
          'Reminder 3 of an earlier sending was marked as spam. The Request was sent again since then.',
        ],
      ])('say in the History which one it was: %s, earlier: %s', async (event, isOld, sentence) => {
        answers[OPEN] = gone('DELIVERED', {
          history: [entry('1', { event, reminder: 3, earlierSending: isOld })],
        });
        await open('/requests/one');
        expect(text()).toContain(sentence);
        expect(text()).not.toContain('{{');
      });

      it('say that the first email never arrived, and that a reminder was sent', async () => {
        answers[OPEN] = reminded(
          { sent: 1, most: 4, nextOn: '2027-01-11' },
          { emailState: 'SENT', remindedOn: '2027-01-04' },
        );
        await open('/requests/one');
        expect(text()).toContain(
          'The first email never reached the Old Practice. A reminder was sent on Monday, 4 January 2027.',
        );
        expect(text()).toContain(words.sending.email.SENT);
        expect(text()).not.toContain(words.sending.email.FAILED);
      });
    });

    describe('a pause of the reminders', () => {
      const PAUSE = `POST practices/${PRACTICE}/requests/one/pause`;
      const END = `${PAUSE}/end`;
      const its = words.pause;
      const DAYS = { firstDay: '2027-01-05', lastDay: '2027-06-14' };
      const REASON = 'They move to other rooms';
      /** As the server says it. */
      const NOTHING = { why: null, pausedUntil: null, pauseReason: null, askedOn: null };
      const LINK = { linkWorks: true, goOn: true };
      const saysNo = (status: number, code: string, more: object) => () =>
        Response.json(
          { type: 'about:blank', status, code, ...more },
          { status, headers: { 'Content-Type': 'application/problem+json' } },
        );
      const paused = (more: object = {}, status = 'SENT') =>
        gone('DELIVERED', {
          status,
          sent: {
            ...{ address: ADDRESS, urgent: false, emailState: 'DELIVERED', earlier: [] },
            reminders: {
              ...{ sent: 1, most: 4, nextOn: '2027-01-11' },
              ...{ ...NOTHING, ...DAYS, ...LINK, ...more },
            },
          },
        });
      const day = () => screen.getByRole<HTMLInputElement>('textbox', { name: its.day });
      const reason = () => screen.getByRole<HTMLTextAreaElement>('textbox', { name: its.reason });
      const type = (box: HTMLElement, value: string) =>
        fireEvent.change(box, { target: { value } });
      const LONGER = { linkEnds: '2027-03-05', extendTo: '2027-03-29', latest: '2027-03-02' };
      const QUESTION =
        'The link ends on Friday, 5 March 2027. Extend it until Monday, 29 March 2027?';

      beforeEach(() => {
        answers[OPEN] = paused();
        answers[PAUSE] = () => {
          answers[OPEN] = paused({ pausedUntil: '2027-03-15', pauseReason: REASON });
          return nothing();
        };
      });

      it('begins with a day and a reason, and says until when', async () => {
        await open('/requests/one');
        await press(its.start);
        expect(document.activeElement).toBe(day());
        expect(text()).toContain(
          'From Tuesday, 5 January 2027 to Monday, 14 June 2027, by the calendar at the Old Practice.',
        );
        expect(text()).toContain("Don't write medical details.");
        type(day(), '15/3/2027');
        type(reason(), REASON);
        await press(its.start);
        expect(bodies(PAUSE)).toEqual([{ pressedBy: EMAIL, until: '15/3/2027', reason: REASON }]);
        expect(focused()).toBe(its.done.paused);
        expect(text()).toContain('Paused until Monday, 15 March 2027. The link still works.');
        expect(text()).toContain(`Reason: ${REASON}`);
        expect(button(its.start)).toBeNull();
      });

      it('is changed from what it is now, and can stay as it is', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01', pauseReason: 'Away' });
        await open('/requests/one');
        await press(its.change);
        expect([day().value, reason().value]).toEqual(['1/2/2027', 'Away']);
        await press(its.keep);
        expect(focused()).toBe(its.change);
        expect(times(PAUSE)).toBe(0);
        await press(its.change);
        type(day(), '15/3/2027');
        await press(its.save);
        expect(bodies(PAUSE)).toEqual([
          { pressedBy: EMAIL, until: '15/3/2027', reason: 'Away', shownUntil: '2027-02-01' },
        ]);
        expect(focused()).toBe(its.done.changed);
      });

      it('can be ended, as the one that the page shows', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01' });
        answers[END] = () => {
          answers[OPEN] = paused();
          return nothing();
        };
        await open('/requests/one');
        await press(its.end);
        expect(bodies(END)).toEqual([{ pressedBy: EMAIL, shownUntil: '2027-02-01' }]);
        expect(focused()).toBe(its.done.ended);
        expect(text()).not.toContain('Paused until');
        expect(button(its.start)).not.toBeNull();
      });

      it('that was set before can be ended also where none can begin', async () => {
        answers[OPEN] = paused({
          ...{ pausedUntil: '2027-02-01', firstDay: null, lastDay: null },
        });
        await open('/requests/one');
        expect(button(its.change)).toBeNull();
        expect(button(its.end)).not.toBeNull();
        cleanup();
        answers[OPEN] = paused({ ...NOTHING, firstDay: null, lastDay: null });
        await open('/requests/one');
        expect(button(its.start)).toBeNull();
      });

      it('says that the link works only when it does', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01', linkWorks: false });
        await open('/requests/one');
        expect(text()).toContain('Paused until Monday, 1 February 2027.');
        expect(text()).not.toContain(its.linkWorks);
      });

      it.each([
        [true, its.done.ended, 'Reminders go on from that day.'],
        [false, its.done.endedNone, 'No reminder of your practice follows after it.'],
      ])('says what follows after it: %s', async (goOn, says, help) => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01', goOn });
        answers[END] = () => {
          answers[OPEN] = paused({ goOn });
          return nothing();
        };
        await open('/requests/one');
        await press(its.change);
        expect(text()).toContain(help);
        await press(its.keep);
        await press(its.end);
        expect(focused()).toBe(says);
      });

      it('is shown and can be ended while the Old Practice has nothing to do', async () => {
        const waiting = { firstDay: null, lastDay: null, nextOn: null, goOn: null };
        const helps = (more: object) => paused({ ...waiting, ...more }, 'CANNOT_UPLOAD');
        answers[OPEN] = helps({ pausedUntil: '2027-02-01', pauseReason: REASON });
        answers[END] = () => {
          answers[OPEN] = helps({});
          return nothing();
        };
        await open('/requests/one');
        expect(text()).toContain(`Reason: ${REASON}`);
        expect(button(its.change)).toBeNull();
        await press(its.end);
        expect(bodies(END)).toEqual([{ pressedBy: EMAIL, shownUntil: '2027-02-01' }]);
        expect(focused()).toBe(its.done.endedOnly);
      });

      it('sends the day that the form began with, until somebody heard of another one', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01' });
        await open('/requests/one');
        await press(its.change);
        type(day(), '15/3/2027');
        // A colleague changed it, and the page loads that because of something else.
        answers[OPEN] = paused({ pausedUntil: '2027-02-10' });
        answers[`POST practices/${PRACTICE}/requests/one/notes`] = nothing;
        type(screen.getByRole('textbox', { name: words.note.box }), 'They called');
        await press(words.note.save);
        expect(text()).toContain('Paused until Wednesday, 10 February 2027.');
        const done = answers[PAUSE];
        answers[PAUSE] = problem(409, 'request-changed');
        await press(its.save);
        expect(focused()).toBe(its.refused['request-changed']);
        if (done) {
          answers[PAUSE] = done;
        }
        await press(its.save);
        expect(bodies(PAUSE)).toEqual(
          ['2027-02-01', '2027-02-10'].map((shownUntil) => ({
            ...{ pressedBy: EMAIL, until: '15/3/2027', reason: '', shownUntil },
          })),
        );
      });

      it('can not be changed while it is being ended', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01' });
        answers[END] = () => new Promise(() => undefined);
        await open('/requests/one');
        await press(its.end);
        expect(button(its.change)?.getAttribute('aria-disabled')).toBe('true');
        await press(its.change);
        expect(screen.queryByRole('textbox', { name: its.day })).toBeNull();
      });

      it.each(Object.keys(its.wrong) as (keyof typeof its.wrong)[])(
        'needs a day that is possible: %s',
        async (why) => {
          answers[PAUSE] = saysNo(422, 'day-wrong', {
            ...{ why, first: '2027-01-06', last: '2027-06-15' },
          });
          await open('/requests/one');
          await press(its.start);
          type(day(), 'someday');
          type(reason(), REASON);
          await press(its.start);
          expect(document.activeElement).toBe(day());
          expect(text()).toContain(
            its.wrong[why]
              .replace('{{first}}', 'Wednesday, 6 January 2027')
              .replace('{{last}}', 'Tuesday, 15 June 2027'),
          );
          expect([day().value, reason().value]).toEqual(['someday', REASON]);
        },
      );

      it('says at the reason that it is too long', async () => {
        answers[PAUSE] = problem(422, 'reason-too-long');
        await open('/requests/one');
        await press(its.start);
        await press(its.start);
        expect(document.activeElement).toBe(reason());
        expect(text()).toContain(its.reasonTooLong);
      });

      it('asks before the link gets longer, and extends it to that day', async () => {
        const done = answers[PAUSE];
        answers[PAUSE] = saysNo(409, 'link-too-short', LONGER);
        await open('/requests/one');
        await press(its.start);
        type(day(), '15/3/2027');
        await press(its.start);
        expect(focused()).toBe(QUESTION);
        expect(text()).toContain('you can pause until Tuesday, 2 March 2027 at the latest.');
        // Nobody knows whether it arrived, so the same question can be answered again.
        answers[PAUSE] = () => Promise.reject(new TypeError('failed'));
        await press(its.extend);
        expect(focused()).toBe(its.refused.failed);
        expect(text()).toContain(QUESTION);
        if (done) {
          answers[PAUSE] = done;
        }
        await press(its.extend);
        expect(bodies(PAUSE).slice(1)).toEqual(
          [1, 2].map(() => ({
            ...{ pressedBy: EMAIL, until: '15/3/2027', reason: '', extendTo: '2027-03-29' },
          })),
        );
        expect(focused()).toBe(its.done.paused);
      });

      it('goes back to the day when somebody says no to a longer link', async () => {
        answers[PAUSE] = saysNo(409, 'link-too-short', LONGER);
        await open('/requests/one');
        await press(its.start);
        type(day(), '15/3/2027');
        type(reason(), REASON);
        await press(its.start);
        await press(its.earlier);
        expect(document.activeElement).toBe(day());
        expect([day().value, reason().value]).toEqual(['15/3/2027', REASON]);
        expect(text()).toContain('you can pause until Tuesday, 2 March 2027 at the latest.');
        expect(text()).not.toContain(QUESTION);
        expect(times(PAUSE)).toBe(1);
        // Where no day is possible without that, none is named.
        answers[PAUSE] = saysNo(409, 'link-too-short', { ...LONGER, latest: null });
        await press(its.start);
        expect(text()).toContain(QUESTION);
        expect(text()).not.toContain('Without extending');
      });

      it.each([
        [409, 'request-changed', 1],
        [409, 'link-ended', 1],
        [409, 'request-ended', 1],
        [503, 'temporarily-unavailable', 0],
        [403, 'practice-suspended', 1],
      ] as const)('says that nothing was changed: %i %s', async (status, code, again) => {
        answers[PAUSE] = problem(status, code);
        await open('/requests/one');
        const before = times(OPEN);
        await press(its.start);
        type(day(), '15/3/2027');
        await press(its.start);
        expect(focused()).toBe(its.refused[code]);
        expect(times(OPEN)).toBe(before + again);
        expect(day().value).toBe('15/3/2027');
      });

      it('says when it can be changed again', async () => {
        answers[PAUSE] = saysNo(429, 'date-limit', { nextAt: '2027-01-05T03:04:05Z' });
        await open('/requests/one');
        await press(its.start);
        await press(its.start);
        expect(focused()).toMatch(/^Nothing was changed.*You can change it at .+2027/);
      });

      it('and a day that the Old Practice chose are both shown', async () => {
        answers[OPEN] = paused({ pausedUntil: '2027-02-01', askedOn: '2027-01-18' });
        await open('/requests/one');
        expect(text()).toContain('Paused until Monday, 1 February 2027.');
        expect(text()).toContain('Old practice asked for a reminder on Monday, 18 January 2027.');
      });

      it.each([
        ['REMINDERS_PAUSED', undefined, '2027-02-01', 'were paused until 1 February 2027.'],
        [
          ...(['REMINDERS_PAUSED', '2027-02-01', '2027-03-15'] as const),
          'It was until 1 February 2027, and is now until 15 March 2027.',
        ],
        [
          ...(['REMINDERS_PAUSED', '2027-02-01', '2027-02-01'] as const),
          'The reason for the pause of the reminders was changed. The pause is still until 1 February 2027.',
        ],
        ['PAUSE_ENDED', '2027-02-01', undefined, 'ended early. It was until 1 February 2027.'],
        ['REMINDER_CHOSEN', undefined, '2027-01-18', 'asked for a reminder on 18 January 2027.'],
        [
          ...(['REMINDER_CHOSEN', '2027-01-18', '2027-01-20'] as const),
          'asked for a reminder on 20 January 2027, and not on 18 January 2027 any more.',
        ],
        [
          ...(['LINK_EXTENDED', '2027-03-05', '2027-03-29'] as const),
          'It worked until 5 March 2027, and works now until 29 March 2027.',
        ],
        ['LINK_EXTENDED', undefined, undefined, words.history.event.LINK_EXTENDED],
        ['REMINDER_MADE', undefined, '2027-01-18', 'it asked for a reminder on 18 January 2027.'],
      ])('is in the History: %s, %s, %s', async (event, dayBefore, dayAfter, sentence) => {
        answers[OPEN] = gone('DELIVERED', {
          history: [entry('1', { event, dayBefore, dayAfter })],
        });
        await open('/requests/one');
        expect(text()).toContain(sentence);
        expect(text()).not.toMatch(/\{\{|Invalid|undefined/);
      });

      it('leaves an earlier sending as such in the History', async () => {
        const asked = { dayAfter: '2027-01-18', earlierSending: true };
        answers[OPEN] = gone('DELIVERED', {
          history: [entry('1', { event: 'SENT_EMAIL_CAME_BACK', ...asked })],
        });
        await open('/requests/one');
        expect(text()).toContain(
          'The reminder that the Old Practice asked for on 18 January 2027 came back. The Request was sent again since then.',
        );
      });
    });

    describe('again', () => {
      const AGAIN = `POST practices/${PRACTICE}/requests/one/send-again`;
      const NEW = 'desk@harbour.example';
      const old = {
        ...{ address: ADDRESS, urgent: true, emailState: 'DELIVERED' },
        ...{ addressNews: 'REPLACED', earlier: [] as object[] },
      };
      const again = (more: object = {}, sent: object = {}, status = 'SENT') =>
        ready(
          { version: 4, address: NEW, confirmedOn: '2026-12-20', ...more },
          { status, sent: { ...old, ...sent } },
        );

      it('show the address of now, its day, and send to that one', async () => {
        answers[OPEN] = again();
        answers[AGAIN] = () => {
          answers[OPEN] = again({
            version: 5,
            pending: { by: 'Kim Invented', address: NEW, millisecondsLeft: 1_000 },
          });
          return nothing();
        };
        await open('/requests/one');
        expect(text()).toContain(`Sent to${ADDRESS}`);
        expect(text()).toContain(words.addressNews.REPLACED);
        expect(text()).toContain(`Confirmed email address${NEW}`);
        expect(text()).toContain('Confirmed by phone on20 December 2026');
        // Whatever it was the last time, somebody chooses it again.
        expect(
          screen.getByRole<HTMLInputElement>('checkbox', { name: 'Mark it as urgent' }),
        ).toHaveProperty('checked', false);
        expect(button(GO)).toBeNull();
        screen.getByRole('button', { name: said.sendAgain }).focus();
        await press(said.sendAgain);
        expect(bodies(AGAIN)).toEqual([
          { pressedBy: EMAIL, address: NEW, urgent: false, version: 4 },
        ]);
        expect(times(SEND)).toBe(0);
        expect(focused()).toBe('Sending');
        answers[OPEN] = gone('SENT', {
          sent: {
            ...{ address: NEW, urgent: false, emailState: 'SENT' },
            earlier: [{ address: ADDRESS, at: '2026-12-01T01:02:03Z', emailState: 'DELIVERED' }],
          },
        });
        await pass(1_000);
        await pass(2_000);
        expect(text()).toContain(said.done.sent);
        expect(text()).toContain(`Sent to${NEW}`);
        const earlier = screen.getByText('1 earlier sending').closest('details');
        expect(earlier?.open).toBe(false);
        expect(earlier?.textContent).toMatch(new RegExp(`${ADDRESS}.*December 2026.*Delivered`));
        expect(button(said.sendAgain)).toBeNull();
      });

      it('say after an undo that the old link stays dead', async () => {
        answers[OPEN] = again({
          version: 5,
          pending: { by: 'Kim Invented', address: NEW, millisecondsLeft: 9_000 },
        });
        answers[UNDO] = () => {
          answers[OPEN] = again({ version: 6 });
          return nothing();
        };
        await open('/requests/one');
        await press('Undo');
        expect(text()).toContain("Nothing was sent. The old link still doesn't work.");
        expect(text()).not.toContain(said.done.sent);
        expect(button(said.sendAgain)).not.toBeNull();
      });

      it.each(['SENT', 'OPENED', 'CANNOT_UPLOAD'])('are possible at %s', async (status) => {
        answers[OPEN] = again({}, { addressNews: 'CONFIRMED_AGAIN' }, status);
        await open('/requests/one');
        expect(text()).toContain(words.addressNews.CONFIRMED_AGAIN);
        expect(button(said.sendAgain)).not.toBeNull();
      });

      it.each([
        ['CHANGE_PROPOSED', 'PROPOSED'],
        ['ADDRESS_STOPPED', 'STOPPED'],
        ['SECOND_PERSON', 'REPLACED'],
      ] as const)('say why nobody can: %s', async (why, addressNews) => {
        answers[OPEN] = again(
          { missing: [why], address: undefined, confirmedOn: undefined },
          { addressNews },
        );
        await open('/requests/one');
        expect(text()).toContain(words.addressNews[addressNews]);
        expect(text()).toContain(words.missing.why[why]);
        expect(screen.getByRole('link', { name: words.missing.toOldPractice })).toBeTruthy();
        expect(button(said.sendAgain)).toBeNull();
      });

      it('name the reason of the own email once, and none for an old address', async () => {
        const none = { missing: ['ADDRESS_STOPPED'], address: undefined };
        answers[OPEN] = again(none, { emailState: 'NO_MAILBOX', addressNews: 'STOPPED' });
        await open('/requests/one');
        expect(text()).toContain('No practice can send a Request to this address until');
        expect(text()).not.toContain(words.addressNews.STOPPED);
        cleanup();
        answers[OPEN] = again({}, { emailState: 'NO_MAILBOX' });
        await open('/requests/one');
        expect(text()).toContain(`Email${said.email.NO_MAILBOX}`);
        expect(text()).not.toContain('Phone the Old Practice: ');
      });

      it('are named in the list, and can be shown alone', async () => {
        const changed = [
          row('a'),
          row('b', { addressNews: 'REPLACED', emailState: 'RETURNED', toSendAgain: true }),
          row('c', { addressNews: 'STOPPED', emailState: 'RETURNED' }),
          row('d', { addressNews: 'PROPOSED', onHold: true }),
          row('e', { addressNews: 'REPLACED', emailState: 'RETURNED', aboutToLeave: true }),
          row('g', { addressNews: 'REPLACED', status: 'BEING_CHECKED' }),
          row('h', { addressNews: 'CONFIRMED_AGAIN', emailState: 'RETURNED' }),
        ];
        const later = row('f', { addressNews: 'CONFIRMED_AGAIN', toSendAgain: true });
        const place = { id: 'e', since: '2026-12-01T01:02:03Z' };
        answers[LIST] = () =>
          Response.json(
            (bodies(LIST).at(-1) as { after?: object } | undefined)?.after
              ? { requests: [later] }
              : { requests: changed, next: place, toSendAgain: 2 },
          );
        await open('/requests');
        expect(rows()[0]).not.toMatch(/address/);
        expect(rows()[1]).toContain('The email address has changed. Send again');
        expect(rows()[1]).not.toContain('came back');
        expect(rows()[2]).toContain(
          "The email came backThe email address can't be used now. Phone the Old Practice",
        );
        expect(rows()[3]).toContain('On holdAn address change is proposed');
        // In the seconds before it leaves, neither the address nor the old email matters.
        expect(rows()[4]).not.toMatch(/Send again|came back/);
        // Nobody can send these now, and the page says why.
        expect(rows()[5]).toContain('The email address has changed');
        expect(rows()[6]).toContain('The address is confirmed again');
        expect(rows().slice(5).join()).not.toMatch(/Send again|came back/);
        await press('To send again (2)');
        expect(rows()).toHaveLength(2);
        expect(rows()[1]).toContain('The address is confirmed again. Send again');
        expect(button('Show more Requests')).toBeNull();
        expect(button('To send again (2)')?.getAttribute('aria-pressed')).toBe('true');
        await press('To send again (2)');
        expect(rows()).toHaveLength(7);
        cleanup();
        answers[LIST] = list([row('a')]);
        await open('/requests');
        expect(text()).not.toContain('To send again');
      });

      it('are still shown alone, at the same place, after one was opened', async () => {
        const last = row('c', { addressNews: 'REPLACED', toSendAgain: true });
        const isRest = () =>
          Boolean((bodies(LIST).at(-1) as { after?: object } | undefined)?.after);
        answers[LIST] = () =>
          Response.json(
            isRest()
              ? { requests: [last] }
              : { requests: [row('a'), row('b')], next: NEXT, toSendAgain: 1 },
          );
        answers[`POST practices/${PRACTICE}/requests/c/open`] = one();
        await open('/requests');
        await press('To send again (1)');
        expect(rows()).toHaveLength(1);
        await follow('Zoë c');
        expect(heading()).toBe('Request');
        await follow('All requests');
        await pass(0);
        expect(button('To send again (1)')?.getAttribute('aria-pressed')).toBe('true');
        expect(rows()).toHaveLength(1);
        expect(focused()).toBe('Zoë c');
        await press('To send again (1)');
        expect(rows()).toHaveLength(3);
      });

      it('say of an earlier email that it never left', async () => {
        const earlier = [{ address: ADDRESS, at: '2026-12-01T01:02:03Z' }];
        answers[OPEN] = gone('SENT', {
          sent: { address: NEW, urgent: false, emailState: 'SENT', earlier },
        });
        await open('/requests/one');
        const details = screen.getByText('1 earlier sending').closest('details');
        expect(details?.textContent).toContain(said.notLeft);
      });

      it.each(['NOT_TRIED', 'FAILED'])(
        'say that the address is stopped, also when the own email is %s',
        async (emailState) => {
          answers[OPEN] = again(
            { missing: ['ADDRESS_STOPPED'], address: undefined },
            { emailState, addressNews: 'STOPPED' },
          );
          await open('/requests/one');
          expect(text()).toContain(words.addressNews.STOPPED);
        },
      );

      it('say of a refused one that its address was replaced', async () => {
        answers[OPEN] = again({}, {}, 'REFUSED');
        await open('/requests/one');
        expect(text()).toContain(words.addressNews.REPLACED);
        expect(button(said.sendAgain)).not.toBeNull();
      });

      it('need a new form and no corrected one without a signature for this Old Practice', async () => {
        answers[OPEN] = again({ missing: ['NEW_SIGNATURE'] });
        await open('/requests/one');
        expect(screen.queryByRole('link', { name: words.missing.toCorrected })).toBeNull();
        const link = screen.getByRole('link', { name: words.answer.new });
        expect(link.getAttribute('href')).toBe('/prepare/pack-of-one/another');
      });

      it('are told apart in the History', async () => {
        answers[OPEN] = gone('SENT', {
          history: [
            entry('3', { event: 'SENT_EMAIL_NEVER_LEFT', earlierSending: true }),
            entry('2', { event: 'SENT_EMAIL_CAME_BACK', earlierSending: true }),
            entry('1', { event: 'SENT_EMAIL_MARKED_AS_SPAM', earlierSending: true }),
          ],
        });
        await open('/requests/one');
        expect(text()).toContain(words.history.earlierSending.SENT_EMAIL_CAME_BACK);
        expect(text()).toContain(words.history.earlierSending.SENT_EMAIL_MARKED_AS_SPAM);
        expect(text()).toContain(words.history.earlierSending.SENT_EMAIL_NEVER_LEFT);
        expect(text()).not.toContain(words.history.event.SENT_EMAIL_CAME_BACK);
        expect(text()).not.toContain(words.history.event.SENT_EMAIL_NEVER_LEFT);
      });
    });

    it('say that an email is delayed, and ask for nothing', async () => {
      answers[OPEN] = gone('DELAYED');
      await open('/requests/one');
      expect(text()).toContain(`Email${said.email.DELAYED}`);
      expect(text()).not.toContain('Phone the Old Practice: ');
    });

    it.each(['ADDRESS', 'SECOND_PERSON', 'ADDRESS_STOPPED', 'CHANGE_PROPOSED'] as const)(
      'lead to the Old Practice: %s',
      async (why) => {
        answers[OPEN] = ready({ missing: [why], address: undefined });
        await open('/requests/one');
        expect(text()).toContain(words.missing.why[why]);
        expect(screen.getByRole('link', { name: words.missing.toOldPractice })).toBeTruthy();
      },
    );

    it('stop asking for an email that waits long', async () => {
      answers[OPEN] = leaving(0);
      await open('/requests/one');
      answers[OPEN] = gone('NOT_SENT');
      for (let second = 0; second < 30; second++) {
        await pass(1_000);
      }
      const before = times(OPEN);
      expect(before).toBeGreaterThan(5);
      for (let second = 0; second < 30; second++) {
        await pass(1_000);
      }
      expect(times(OPEN)).toBe(before);
    });

    it('can be undone, and then sent again', async () => {
      await open('/requests/one');
      await press(GO);
      screen.getByRole('button', { name: 'Undo' }).focus();
      await press('Undo');
      expect(bodies(UNDO)).toEqual([{ pressedBy: EMAIL, version: 1 }]);
      expect(text()).toContain(said.done.undone);
      expect(text()).not.toContain('seconds left');
      expect(focused()).toBe('Send this Request');
      await press(GO);
      expect(bodies(SEND)[1]).toMatchObject({ version: 2 });
      expect(text()).toContain(said.pending);
      expect(text()).not.toContain(said.done.undone);
    });

    it('never count on after an undo whose page did not load', async () => {
      await open('/requests/one');
      await press(GO);
      answers[UNDO] = nothing;
      answers[OPEN] = unreachable;
      await press('Undo');
      expect(text()).toContain(said.done.undone);
      expect(text()).toContain(said.notLoaded);
      expect(button('Undo')).toBeNull();
      expect(text()).not.toContain('seconds left');
      answers[OPEN] = ready({ version: 2 });
      await press('Try again');
      expect(button(GO)).toBeTruthy();
      expect(text()).not.toContain(said.notLoaded);
    });

    it('are the same for a colleague who opens it meanwhile', async () => {
      answers[OPEN] = leaving(4_000, { urgent: true });
      await open('/requests/one');
      expect(text()).toContain('4 seconds left');
      expect(text()).toContain('Pressed byKim Invented');
      expect(text()).toContain('Marked as urgentYes');
      await press('Undo');
      expect(bodies(UNDO)).toHaveLength(1);
    });

    it('say why it was not sent after all', async () => {
      answers[OPEN] = leaving(0);
      await open('/requests/one');
      answers[OPEN] = ready({ version: 2, notSent: 'ADDRESS', missing: ['ADDRESS'] });
      await pass(2_000);
      expect(reason()).toContain(
        `This Request wasn't sent after somebody pressed "Send". ${words.missing.why.ADDRESS}`,
      );
      expect(button(GO)).toBeNull();
      expect(text()).not.toContain('The Request is sent.');
    });

    it('name everything that is missing, and lead there', async () => {
      const missing = ['NEW_SIGNATURE', 'PATIENT_CHECK', 'ADDRESS', 'PRACTICE_NOT_CHECKED'];
      answers[OPEN] = ready(
        { missing: [...missing, 'INVENTED_LATER'], address: undefined },
        { canCheckPatient: true },
      );
      await open('/requests/one');
      for (const one of ['NEW_SIGNATURE', 'PATIENT_CHECK', 'ADDRESS', 'PRACTICE_NOT_CHECKED']) {
        expect(rows()).toContain(words.missing.why[one as 'ADDRESS']);
      }
      expect(text()).not.toContain('INVENTED');
      expect(button(GO)).toBeNull();
      await press(words.missing.toPatientCheck);
      expect(focused()).toBe('Check of the patient');
      expect(
        screen
          .getAllByRole('link', { name: words.missing.toCorrected })
          .map((link) => link.getAttribute('href')),
      ).toContain('/prepare/pack-of-one/corrected');
      const ENTRY = `GET practices/${PRACTICE}/directory/entries/harbour`;
      answers[ENTRY] = () =>
        Response.json({
          ...{ oldPractice: ONE.oldPractice, address: 'STOPPED', missingChecks: [] },
          needsSecond: false,
          onlyFilesAcross: false,
          changeProposed: false,
        });
      await follow(words.missing.toOldPractice);
      expect(heading()).toBe('Old Practice');
      expect(text()).toContain(words.call.stopped);
      expect(text()).not.toContain('Email confirmed');
      expect(screen.queryByRole('button', { name: 'Confirm its email address' })).toBeNull();
      // Neither a reload nor whoever signs in next finds it.
      expect((window.history.state as { usr: unknown }).usr).toBeNull();
    });

    it('show another open Request for the same patient first', async () => {
      const others = [{ id: 'two', reference: '222-333', preparedAt: '2026-12-20T13:30:00Z' }];
      answers[OPEN] = ready({ others });
      await open('/requests/one');
      expect(text()).toContain(said.others);
      const link = screen.getByRole('link', { name: /^222-333, prepared on 21 December 2026/ });
      expect(link.getAttribute('href')).toBe('/requests/two');
      await press(GO);
      expect(bodies(SEND)).toHaveLength(1);
    });

    it.each([
      ['request-changed', 409],
      ['address-changed', 409],
      ['names-not-confirmed', 409],
      ['request-not-ready', 409],
      ['request-sent', 409],
      ['request-ended', 409],
      ['practice-not-checked', 403],
      ['product-off', 403],
      ['practice-suspended', 403],
      ['temporarily-unavailable', 503],
    ] as const)('say that nothing was sent: %s', async (code, status) => {
      await open('/requests/one');
      const before = times(OPEN);
      answers[SEND] = problem(status, code);
      await press(GO);
      expect(reason()).toContain(said.refused[code]);
      expect(focused()).toBe(said.refused[code]);
      // What is there now can be something else.
      expect(times(OPEN) > before).toBe(code !== 'temporarily-unavailable');
      expect(text()).not.toContain(said.pending);
    });

    it('ask once whether somebody saw both names, when the form has another one', async () => {
      const namedAs = { name: 'Harbor Med', suburb: 'Kiama', state: 'NSW' };
      answers[OPEN] = ready({}, { namedAs });
      await open('/requests/one');
      expect(text()).toContain('Name on the signed formHarbor Med, Kiama, NSW');
      expect(text()).toContain(
        'The form names Harbor Med, Kiama, NSW. FilesAcross found that this is the same clinic as Harbour Medical, Nowra, NSW.',
      );
      await press(GO);
      expect(text()).toContain(said.seenBothMissing);
      expect(bodies(SEND)).toEqual([]);
      fireEvent.click(screen.getByRole('checkbox', { name: /Harbour Medical/ }));
      expect(text()).not.toContain(said.seenBothMissing);
      await press(GO);
      expect(bodies(SEND)).toEqual([
        { pressedBy: EMAIL, address: ADDRESS, urgent: false, version: 0, staying: 'harbour' },
      ]);
    });

    it.each([
      ['MERGED', { staying: 'Harbour Bay' }],
      ['TWICE_IN_FORM', { staying: 'Harbour Bay', twice: 'OPEN' }],
      ['REJECTED', {}],
    ] as const)('say why nothing can be sent to such an entry: %s', async (missing, more) => {
      const staying = 'staying' in more && {
        staying: { ...REQUEST_ENTRY, id: 'bay', name: more.staying },
      };
      answers[OPEN] = ready(
        { missing: [missing] },
        {
          ...more,
          ...staying,
          oldPractice: { ...REQUEST_ENTRY, rejected: missing === 'REJECTED' },
        },
      );
      await open('/requests/one');
      const why = words.missing.why[missing]
        .replace('{{old}}', 'Harbour Medical')
        .replace('{{staying}}', 'Harbour Bay');
      expect(text()).toContain(why);
      expect(button(GO)).toBeNull();
      expect(text().includes(words.missing.askSupport)).toBe(missing === 'REJECTED');
      expect(screen.queryByRole('link', { name: words.missing.toBoth }) !== null).toBe(
        missing === 'TWICE_IN_FORM',
      );
    });

    it('say when the same clinic has completed the other one already', async () => {
      const staying = { ...REQUEST_ENTRY, id: 'bay', name: 'Harbour Bay' };
      answers[OPEN] = ready({ missing: ['TWICE_IN_FORM'] }, { staying, twice: 'COMPLETE' });
      await open('/requests/one');
      expect(text()).toContain(
        'Harbour Bay has already completed a Request from this form. Close this one.',
      );
      expect(screen.queryByRole('link', { name: words.missing.toBoth })).toBeNull();
    });

    it.each(['MERGED', 'TWICE_IN_FORM'] as const)(
      'name both when it was not sent because of them: %s',
      async (notSent) => {
        const staying = { ...REQUEST_ENTRY, id: 'bay', name: 'Harbour Bay' };
        answers[OPEN] = ready({ notSent, missing: [notSent] }, { staying, twice: 'OPEN' });
        await open('/requests/one');
        const alerts = screen.getAllByRole('alert').map((alert) => alert.textContent);
        expect(alerts.filter((alert) => alert.includes('Harbour Bay'))).toHaveLength(1);
        expect(text()).not.toContain('{{');
      },
    );

    it('say on the page of one that waits for its signature that its clinic was rejected', async () => {
      const oldPractice = { ...REQUEST_ENTRY, rejected: true };
      answers[OPEN] = one({ status: 'WAITING_FOR_SIGNATURE', oldPractice });
      await open('/requests/one');
      expect(text()).toContain(words.request.entry.rejected);
      const correct = screen.getAllByRole('link', { name: words.signing.correct });
      expect(correct[0]?.getAttribute('href')).toBe('/prepare/pack-of-one');
    });

    it('say after its end that its clinic was rejected', async () => {
      const oldPractice = { ...REQUEST_ENTRY, rejected: true };
      answers[OPEN] = one({ status: 'CLOSED', oldPractice });
      await open('/requests/one');
      expect(text()).toContain(words.requests.entryRejected);
      expect(text()).not.toContain(words.request.entry.rejected);
    });

    it('say when it can be sent after too many times', async () => {
      await open('/requests/one');
      answers[SEND] = () =>
        Response.json(
          {
            ...{ type: 'about:blank', status: 429, code: 'sending-limit' },
            nextAt: '2026-12-24T01:00:00Z',
          },
          { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
        );
      await press(GO);
      expect(reason()).toMatch(/too many times .* 24 December 2026/);
    });

    it('do not say that nothing happened when no answer came', async () => {
      await open('/requests/one');
      answers[SEND] = () => {
        answers[OPEN] = leaving(9_000);
        return unreachable();
      };
      await press(GO);
      expect(reason()).toContain(said.refused.failed);
      expect(text()).toContain('9 seconds left');
    });

    it('are not repeated while the answer or the page is on its way', async () => {
      await open('/requests/one');
      answers[SEND] = nothing;
      answers[OPEN] = never;
      await press(GO);
      await press('Please wait');
      expect(bodies(SEND)).toHaveLength(1);
    });

    it.each([
      ['RETURNED', 'The email came back.'],
      ['NO_MAILBOX', 'The email came back.'],
      ['COMPLAINT', 'The email was marked as spam.'],
      [
        'NOT_TRIED',
        "The email service didn't try to deliver this email, and this Request can't be",
      ],
      ['FAILED', 'The email never reached the Old Practice'],
    ])('ask Staff to phone: %s', async (state, start) => {
      answers[OPEN] = gone(state);
      await open('/requests/one');
      expect(text()).toContain(start);
      expect(text()).toContain('Phone the Old Practice: (02) 5550 1234.');
      expect(button(GO)).toBeNull();
      cleanup();
      // Later it doesn't matter any more.
      answers[OPEN] = gone(state, { status: 'COMPLETE' });
      await open('/requests/one');
      expect(text()).toContain(`Sent to${ADDRESS}`);
      expect(text()).not.toContain('Phone the Old Practice: ');
    });

    it('are in the list and in the History', async () => {
      answers[LIST] = list([
        row('a', { status: 'READY_TO_SEND', aboutToLeave: true }),
        row('b', { emailState: 'NO_MAILBOX' }),
        row('c', { emailState: 'DELIVERED' }),
        row('d', { emailState: 'DELAYED' }),
      ]);
      await open('/requests');
      expect(rows()[0]).toContain('Ready to sendAbout to be sent');
      expect(rows()[1]).toContain('SentThe email came back');
      expect(rows()[2]).not.toMatch(/email|About/);
      expect(rows()[3]).toContain('SentThe email is delayed');
      cleanup();
      answers[OPEN] = gone('RETURNED', {
        history: [
          entry('6', { event: 'SENT_EMAIL_CAME_BACK' }),
          entry('5', { event: 'SENT_EMAIL_NEVER_LEFT' }),
          entry('4', { event: 'SENDING_STOPPED', notSent: 'OUR_FAULT' }),
          entry('3', { event: 'SENDING_STOPPED', notSent: 'SENDER_LEFT' }),
          entry('2', { event: 'SENDING_UNDONE' }),
          entry('1', { event: 'SENDING_STARTED' }),
        ],
      });
      await open('/requests/one');
      expect(text()).toContain('The email to the Old Practice came back.');
      expect(text()).toContain(`The Request wasn't sent. ${words.missing.why.SENDER_LEFT}`);
      expect(text()).toContain(`The Request wasn't sent. ${words.missing.why.OUR_FAULT}`);
      expect(text()).toContain('The email never reached the Old Practice.');
      expect(text()).toContain('The sending was undone before the Request left.');
      expect(text()).toContain('"Send" was pressed.');
    });
  });

  describe('and the lock of their link', () => {
    const UNLOCK = `POST practices/${PRACTICE}/requests/one/unlock`;
    const LOCKED_AT = '2026-12-23T01:02:03.456789Z';
    const NOW = 'Unlock the link';
    const said = words.linkLock;
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;
    const sent = (lockedAt: string | null = null, more: object = {}) =>
      one({
        status: 'OPENED',
        sent: {
          ...{ address: 'records@harbour.example', urgent: false, emailState: 'SENT', lockedAt },
          earlier: [],
        },
        ...more,
      });

    beforeEach(() => {
      answers[OPEN] = sent(LOCKED_AT);
      answers[UNLOCK] = () => {
        answers[OPEN] = sent();
        return nothing();
      };
    });

    it('say what to do, and unlock it', async () => {
      await open('/requests/one');
      expect(screen.getByRole('heading', { name: said.title })).toBeTruthy();
      expect(text()).toContain('locked on 23 December 2026');
      expect(text()).toContain('whether they typed the codes: (02) 5550 1234.');
      await press(NOW);
      expect(bodies(UNLOCK)).toEqual([{ pressedBy: EMAIL, lockedAt: LOCKED_AT }]);
      expect(text()).toContain(said.done);
      expect(document.activeElement?.textContent).toBe(said.done);
      expect(screen.queryByRole('heading', { name: said.title })).toBeNull();
      expect(has(NOW)).toBe(false);
    });

    it('say nothing about a link that works', async () => {
      answers[OPEN] = sent();
      await open('/requests/one');
      expect(text()).not.toContain('locked');
      expect(has(NOW)).toBe(false);
    });

    it('show a later lock as it is', async () => {
      await open('/requests/one');
      answers[UNLOCK] = problem(409, 'request-changed');
      answers[OPEN] = sent('2026-12-24T01:02:03Z');
      await press(NOW);
      expect(reason()).toContain(said.refused['request-changed']);
      expect(text()).toContain('locked on 24 December 2026');
      answers[UNLOCK] = nothing;
      // It was locked again before the page came.
      answers[OPEN] = sent('2026-12-25T01:02:03Z');
      await press(NOW);
      expect(bodies(UNLOCK).at(-1)).toMatchObject({ lockedAt: '2026-12-24T01:02:03Z' });
      expect(text()).toContain('locked on 25 December 2026');
      expect(text()).not.toContain(said.done);
      expect(has(NOW)).toBe(true);
    });

    it.each([
      ['it takes too long', problem(503, 'temporarily-unavailable'), 'temporarily-unavailable'],
      ['nothing answers', unreachable, 'failed'],
    ] as const)('can be tried again when %s', async (_, answer, why) => {
      await open('/requests/one');
      answers[UNLOCK] = answer;
      await press(NOW);
      expect(reason()).toContain(said.refused[why]);
      answers[UNLOCK] = nothing;
      answers[OPEN] = sent();
      await press(NOW);
      expect(reason()).toBe('');
      expect(text()).toContain(said.done);
    });

    it('stay unlocked when the page cannot be loaded again', async () => {
      await open('/requests/one');
      answers[UNLOCK] = nothing;
      answers[OPEN] = unreachable;
      await press(NOW);
      expect(text()).toContain(said.done);
      expect(reason()).toContain(said.notLoaded);
      expect(has(NOW)).toBe(false);
      answers[OPEN] = sent();
      await press('Try again');
      expect(reason()).toBe('');
    });

    it('lead to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      answers[UNLOCK] = signedOut;
      answers['GET session'] = signedOut;
      await press(NOW);
      expect(heading()).toBe('Sign in');
    });

    it('are in the list and in the History', async () => {
      answers[LIST] = list([row('a', { locked: true }), row('b', { locked: false })]);
      await open('/requests');
      expect(rows()[0]).toContain('The link is locked');
      expect(rows()[1]).not.toContain('locked');
      cleanup();
      const events = [
        ...(['LINK_OPENED', 'BROWSER_REMEMBERED', 'LINK_OPENED_WITHOUT_CODE'] as const),
        ...(['LINK_WRONG_CODES', 'LINK_LOCKED', 'LINK_UNLOCKED'] as const),
        ...(['LINK_CODE_NEVER_LEFT'] as const),
        ...(['LINK_CODE_CAME_BACK', 'LINK_CODE_MARKED_AS_SPAM'] as const),
      ];
      answers[OPEN] = sent(null, {
        history: events.map((event, at) => entry(String(at + 1), { event })),
      });
      await open('/requests/one');
      for (const event of events) {
        expect(text()).toContain(words.history.event[event]);
      }
    });
  });

  describe('and the time of their link', () => {
    const EXTEND = `POST practices/${PRACTICE}/requests/one/extend`;
    const NOW = 'Extend until 24 March 2027';
    const said = words.linkTime;
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;
    const time = (more: object = {}) => ({
      ...{ until: '2027-02-22T01:00:00Z', untilDay: '2027-02-22', moves: 0 },
      ...{ extendedTo: '2027-03-24', last: false, onHold: false, why: null },
      ...more,
    });
    const sent = (linkTime: object | null = time(), more: object = {}) =>
      one({
        status: 'OPENED',
        sent: {
          ...{ address: 'records@harbour.example', urgent: false, emailState: 'SENT' },
          earlier: [],
        },
        linkTime,
        ...more,
      });
    const longer = { until: '2027-03-24T01:00:00Z', untilDay: '2027-03-24', moves: 1 };

    beforeEach(() => {
      answers[OPEN] = sent();
      answers[EXTEND] = () => {
        answers[OPEN] = sent(time({ ...longer, extendedTo: '2027-04-23' }));
        return nothing();
      };
    });

    it('say until when it works, and make it longer', async () => {
      await open('/requests/one');
      expect(screen.getByRole('heading', { name: said.title })).toBeTruthy();
      expect(text()).toContain('The link of the Old Practice works until 22 February 2027');
      expect(text()).not.toContain(said.last);
      await press(NOW);
      expect(bodies(EXTEND)).toEqual([{ pressedBy: EMAIL, moves: 0, until: '2027-03-24' }]);
      expect(document.activeElement?.textContent).toBe(
        said.done.replace('{{day}}', '24 March 2027'),
      );
      // The next press is another one, and says so.
      expect(has(NOW)).toBe(false);
      await press('Extend until 23 April 2027');
      expect(bodies(EXTEND).at(-1)).toEqual({ pressedBy: EMAIL, moves: 1, until: '2027-04-23' });
    });

    it('ask once, however often it is pressed', async () => {
      await open('/requests/one');
      answers[EXTEND] = () => new Promise<Response>(() => undefined);
      await press(NOW);
      await press(said.busy);
      expect(bodies(EXTEND)).toHaveLength(1);
    });

    it('say nothing when nobody has to know', async () => {
      answers[OPEN] = sent(null);
      await open('/requests/one');
      expect(screen.queryByRole('heading', { name: said.title })).toBeNull();
      expect(text()).not.toContain('Extend until');
    });

    it('say when it is the last time', async () => {
      answers[OPEN] = sent(time({ last: true }));
      await open('/requests/one');
      expect(text()).toContain(said.last);
      expect(has(NOW)).toBe(true);
    });

    it('say that its day moves on while it is on hold', async () => {
      answers[OPEN] = sent(time({ onHold: true }));
      await open('/requests/one');
      expect(text()).toContain(said.onHold);
    });

    it.each(['LONGEST', 'FINISHING', 'OVER', 'NO_LINK'] as const)(
      'say why it cannot be longer: %s',
      async (why) => {
        answers[OPEN] = sent(time({ why, extendedTo: null }));
        await open('/requests/one');
        expect(text()).toContain(said.why[why].replace('{{day}}', '22 February 2027'));
        expect(text()).not.toContain('Extend until');
        expect(text().includes('works until')).toBe(why === 'LONGEST');
      },
    );

    it('never show a code that this page does not know', async () => {
      answers[OPEN] = sent(time({ why: 'INVENTED_LATER', extendedTo: null }));
      await open('/requests/one');
      expect(text()).not.toContain('INVENTED');
      expect(text()).not.toContain('linkTime');
    });

    it.each([
      ['request-changed', time({ ...longer, extendedTo: '2027-04-23' })],
      ['link-longest', time({ why: 'LONGEST', extendedTo: null })],
      ['link-ended', time({ why: 'OVER', extendedTo: null })],
      ['request-ended', null],
    ] as const)('show how it stands after %s', async (code, now) => {
      await open('/requests/one');
      answers[EXTEND] = problem(409, code);
      answers[OPEN] = sent(now);
      await press(NOW);
      expect(reason()).toContain(said.refused[code]);
      expect(has(NOW)).toBe(false);
      expect(text()).not.toContain('It is the same link');
    });

    it.each([
      ['it takes too long', problem(503, 'temporarily-unavailable'), 'temporarily-unavailable'],
      ['nothing answers', unreachable, 'failed'],
    ] as const)('can be tried again when %s, which counts once', async (_, answer, why) => {
      await open('/requests/one');
      answers[EXTEND] = answer;
      await press(NOW);
      expect(reason()).toContain(said.refused[why]);
      answers[EXTEND] = nothing;
      answers[OPEN] = sent(time(longer));
      await press(NOW);
      expect(bodies(EXTEND)[1]).toEqual(bodies(EXTEND)[0]);
      expect(reason()).toBe('');
      expect(text()).toContain('It is the same link');
    });

    it('say nothing that can be wrong after an answer that was lost', async () => {
      await open('/requests/one');
      answers[EXTEND] = unreachable;
      await press(NOW);
      answers[EXTEND] = problem(409, 'request-changed');
      answers[OPEN] = sent(time({ ...longer, extendedTo: '2027-04-23' }));
      await press(NOW);
      expect(reason()).toContain(said.refused.repeated);
      expect(text()).not.toContain('Nothing was changed');
    });

    it('stay longer when the page cannot be loaded again', async () => {
      await open('/requests/one');
      answers[EXTEND] = nothing;
      answers[OPEN] = unreachable;
      await press(NOW);
      expect(text()).toContain('It is the same link');
      expect(reason()).toContain(said.notLoaded);
      answers[OPEN] = sent(time(longer));
      await press('Try again');
      expect(reason()).toBe('');
    });

    it('lead to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      answers[EXTEND] = signedOut;
      answers['GET session'] = signedOut;
      await press(NOW);
      expect(heading()).toBe('Sign in');
    });

    it('are in the list and in the History', async () => {
      answers[LIST] = list([
        row('a', { linkEndsOn: '2027-02-22', linkOver: false }),
        row('b', { linkEndsOn: '2027-02-22', linkOver: true }),
        row('c', { linkEndsOn: null, linkOver: false }),
      ]);
      await open('/requests');
      expect(rows()[0]).toContain('The link ends on 22 February 2027');
      expect(rows()[1]).toContain('The link has ended');
      expect(rows()[1]).not.toContain('22 February');
      expect(rows()[2]).not.toContain('link');
      cleanup();
      answers[OPEN] = sent(time(), {
        history: [
          entry('2', { event: 'LINK_END_WARNED' }),
          entry('1', { event: 'LINK_END_WARNED', dayAfter: '2027-02-22' }),
        ],
      });
      await open('/requests/one');
      expect(text()).toContain(words.history.event.LINK_END_WARNED);
      expect(text()).toContain('told by email that the link ends on 22 February 2027.');
    });
  });

  describe('and the answer of the Old Practice', () => {
    const RESUME = `POST practices/${PRACTICE}/requests/one/resume`;
    const AGAIN = `POST practices/${PRACTICE}/requests/one/send-again`;
    const NOW = 'Resume';
    const said = words.answer;
    const has = (name: string) => screen.queryByRole('button', { name }) !== null;
    const given = (id: string, kind: string, reason?: string) => ({
      ...{ id, kind, at: '2026-12-23T01:02:03Z' },
      ...(reason !== undefined && { reason }),
    });
    const sent = {
      ...{ address: 'records@harbour.example', urgent: true, emailState: 'DELIVERED' },
      earlier: [],
    };
    const cannotUpload = (more: object = {}) =>
      one({
        ...{ status: 'CANNOT_UPLOAD', sent, signedForm: SIGNED_FORM },
        answers: [given('second', 'PHONE_FIRST', 'The parents live apart.')],
        resume: { until: '2027-02-22T01:02:03Z', link: 'WORKS' },
        ...more,
      });
    const sending = {
      ...{ version: 3, address: 'records@harbour.example', urgent: false },
      ...{ missing: [] as string[], others: [], deletesUnsentFiles: true },
    };
    const refused = (more: object = {}) =>
      one({
        ...{ status: 'REFUSED', sent, signedForm: SIGNED_FORM, sending },
        ...{ answers: [given('no', 'NOT_A_PATIENT')], stop: stoppable(0, 60) },
        ...more,
      });
    const opened = () => one({ status: 'OPENED', sent, answers: [given('second', 'PHONE_FIRST')] });

    beforeEach(() => {
      answers[OPEN] = cannotUpload();
      answers[RESUME] = () => {
        answers[OPEN] = opened();
        return nothing();
      };
    });

    it('is shown as its own words, with whom to phone', async () => {
      const written = '<b>See</b> https://trap.example/ {{name}}';
      answers[OPEN] = cannotUpload({ answers: [given('second', 'NEEDS_HELP', written)] });
      await open('/requests/one');
      expect(screen.getByRole('heading', { name: said.title })).toBeTruthy();
      expect(text()).toContain('AnswerI need help uploading');
      expect(text()).toContain('Answered on23 December 2026');
      expect(text()).toContain('From Harbour Medical' + written);
      expect(screen.getByText(written).getAttribute('dir')).toBe('auto');
      expect(screen.queryByRole('link', { name: /trap/ })).toBeNull();
      expect(text()).toContain('Phone the Old Practice: (02) 5550 1234.');
      expect(text()).toContain(said.usb);
    });

    it.each(['NEEDS_HELP', 'PHONE_FIRST', 'NOT_A_PATIENT', 'CANNOT_SEND'] as const)(
      'is named: %s',
      async (kind) => {
        answers[OPEN] = cannotUpload({ answers: [given('second', kind)] });
        await open('/requests/one');
        expect(text()).toContain(`Answer${said.kind[kind]}`);
        expect(text()).toContain(said.noReason);
      },
    );

    it('is never a code, also when this page does not know it', async () => {
      answers[OPEN] = cannotUpload({ answers: [given('second', 'INVENTED_LATER')] });
      await open('/requests/one');
      expect(text()).toContain(said.unknown);
      expect(text()).not.toContain('INVENTED');
    });

    it('can be followed by Resume, with the end of the link', async () => {
      await open('/requests/one');
      expect(text()).toContain('still works, until 22 February 2027');
      await press(NOW);
      expect(bodies(RESUME)).toEqual([{ pressedBy: EMAIL, answer: 'second' }]);
      expect(text()).toContain(said.done);
      expect(document.activeElement?.textContent).toBe(said.done);
      expect(has(NOW)).toBe(false);
      // It stays there, folded.
      const earlier = screen.getByText('1 earlier answer').closest('details');
      expect(earlier?.open).toBe(false);
      expect(earlier?.textContent).toContain(said.kind.PHONE_FIRST);
    });

    it.each([
      ['LOCKED', 'resumeLocked', 'doneLocked'],
      ['ON_HOLD', 'resumeOnHold', 'doneOnHold'],
    ] as const)('is not said to work when it is %s', async (link, before, after) => {
      const itsLink = {
        ...sent,
        ...(link === 'LOCKED' && { lockedAt: '2026-12-24T01:02:03Z' }),
      };
      answers[OPEN] = cannotUpload({
        sent: itsLink,
        resume: { until: '2027-02-22T01:02:03Z', link },
      });
      answers[RESUME] = () => {
        answers[OPEN] = one({
          ...{ status: 'OPENED', sent: itsLink },
          answers: [given('second', 'PHONE_FIRST')],
        });
        return nothing();
      };
      await open('/requests/one');
      expect(text()).toContain(said[before]);
      expect(text()).not.toContain('still works');
      await press(NOW);
      expect(text()).toContain(said[after]);
      expect(text()).not.toContain('can use the same link');
    });

    it('that is newer than the one on the page is read before Resume', async () => {
      await open('/requests/one');
      answers[RESUME] = problem(409, 'request-changed');
      answers[OPEN] = cannotUpload({
        answers: [given('third', 'NEEDS_HELP', 'Another one'), given('second', 'PHONE_FIRST')],
      });
      await press(NOW);
      expect(reason()).toContain(said.refused['request-changed']);
      expect(text()).toContain('Another one');
      answers[RESUME] = nothing;
      await press(NOW);
      expect(bodies(RESUME).at(-1)).toMatchObject({ answer: 'third' });
    });

    it.each([
      ['it takes too long', problem(503, 'temporarily-unavailable'), 'temporarily-unavailable'],
      ['nothing answers', unreachable, 'failed'],
    ] as const)('can be resumed again when %s', async (_, answer, why) => {
      await open('/requests/one');
      answers[RESUME] = answer;
      await press(NOW);
      expect(reason()).toContain(said.refused[why]);
      answers[RESUME] = nothing;
      answers[OPEN] = opened();
      await press(NOW);
      expect(reason()).toBe('');
      expect(text()).toContain(said.done);
    });

    it('stays resumed when the page cannot be loaded again', async () => {
      await open('/requests/one');
      answers[RESUME] = nothing;
      answers[OPEN] = unreachable;
      await press(NOW);
      expect(text()).toContain(said.done);
      expect(reason()).toContain(said.notLoaded);
      expect(has(NOW)).toBe(false);
      answers[OPEN] = opened();
      await press('Try again');
      expect(reason()).toBe('');
    });

    it('leads to another form when the link is over', async () => {
      await open('/requests/one');
      answers[RESUME] = problem(409, 'link-ended');
      answers[OPEN] = cannotUpload({
        resume: { until: '2026-12-01T01:02:03Z', link: 'ENDED' },
      });
      await press(NOW);
      expect(reason()).toContain(said.refused['link-ended']);
      expect(text()).toContain(said.over);
      expect(text()).toContain(said.overNew);
      expect(has(NOW)).toBe(false);
      expect(screen.getByRole('link', { name: said.new }).getAttribute('href')).toBe(
        '/prepare/pack-of-one/another',
      );
    });

    it('leads to no other form when it can be sent again to another address', async () => {
      answers[OPEN] = cannotUpload({
        sent: { ...sent, addressNews: 'REPLACED' },
        resume: { until: '2026-12-01T01:02:03Z', link: 'ENDED' },
        sending,
      });
      await open('/requests/one');
      expect(text()).toContain(said.over);
      expect(text()).not.toContain(said.overNew);
      expect(has(words.sending.sendAgain)).toBe(true);
    });

    it('leads to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      answers[RESUME] = signedOut;
      answers['GET session'] = signedOut;
      await press(NOW);
      expect(heading()).toBe('Sign in');
    });

    it('can be followed by sending it again, by another Old Practice, or by its end', async () => {
      answers[OPEN] = refused();
      await open('/requests/one');
      expect(text()).toContain(said.refusedHelp);
      expect(has(NOW)).toBe(false);
      expect(screen.getByRole('link', { name: said.another }).getAttribute('href')).toBe(
        '/prepare/pack-of-one/another',
      );
      expect(text()).toContain(words.stop.helpRefused);
      expect(has(words.stop.close)).toBe(true);
      expect(has(words.stop.withdraw)).toBe(true);
      expect(text()).toContain(words.sending.helpAgain);
      expect(text()).toContain(
        "Files that the Old Practice added but hasn't sent yet will be deleted.",
      );
      // It was urgent the last time, which says nothing about this time.
      const urgent = screen.getByRole<HTMLInputElement>('checkbox', { name: 'Mark it as urgent' });
      expect(urgent.checked).toBe(false);
      answers[AGAIN] = () => {
        const pending = { by: 'Kim', address: sending.address, millisecondsLeft: 9_000 };
        answers[OPEN] = refused({ sending: { ...sending, version: 4, pending } });
        return nothing();
      };
      await press('Send the Request again');
      expect(bodies(AGAIN)).toEqual([
        { pressedBy: EMAIL, address: sending.address, urgent: false, version: 3 },
      ]);
      expect(text()).toContain(words.sending.pending);
      answers[`POST practices/${PRACTICE}/requests/one/undo`] = () => {
        answers[OPEN] = refused({ sending: { ...sending, version: 5 } });
        return nothing();
      };
      await press('Undo');
      expect(text()).toContain(words.sending.done.undoneAgain);
      expect(text()).not.toContain(words.sending.done.undone);
    });

    it('says nothing about unsent files while nobody can add one, or before the first time', async () => {
      const unsent = words.sending.deletesUnsent;
      answers[OPEN] = refused({ sending: { ...sending, deletesUnsentFiles: false } });
      const page = await open('/requests/one');
      expect(text()).toContain(words.sending.helpAgain);
      expect(text()).not.toContain(unsent);
      page.unmount();
      answers[OPEN] = one({ status: 'READY_TO_SEND', signedForm: SIGNED_FORM, sending });
      await open('/requests/one');
      expect(text()).toContain(words.sending.help);
      expect(text()).not.toContain(unsent);
    });

    it('is not taken for sent when a colleague ended it before it left again', async () => {
      const pending = { by: 'Kim', address: sending.address, millisecondsLeft: 1_000 };
      answers[OPEN] = refused({ sending: { ...sending, pending } });
      await open('/requests/one');
      answers[OPEN] = refused({
        ...{ status: 'CLOSED', sending: undefined, stop: undefined },
        history: [
          entry('4', { event: 'REQUEST_STATUS_CHANGED', from: 'REFUSED', to: 'CLOSED' }),
          entry('3', { event: 'SENDING_STARTED' }),
          entry('2', { event: 'REQUEST_STATUS_CHANGED', from: 'OPENED', to: 'REFUSED' }),
          entry('1', { event: 'REQUEST_STATUS_CHANGED', from: 'READY_TO_SEND', to: 'SENT' }),
        ],
      });
      await pass(1_000);
      await pass(2_000);
      expect(text()).toContain(words.sending.done.ended);
      expect(text()).not.toContain(words.sending.done.sent);
    });

    it.each(['before the page knew that it left', 'after that'])(
      'is not taken for unsent when somebody closed it %s',
      async (when) => {
        const pending = { by: 'Kim', address: sending.address, millisecondsLeft: 1_000 };
        answers[OPEN] = refused({ sending: { ...sending, pending } });
        await open('/requests/one');
        const left = [
          entry('4', { event: 'REQUEST_STATUS_CHANGED', from: 'REFUSED', to: 'SENT' }),
          entry('3', { event: 'SENDING_STARTED' }),
        ];
        const waiting = { ...sent, emailState: 'NOT_SENT' };
        const over = { sending: undefined, stop: undefined, sent: waiting };
        const closed = refused({
          ...{ status: 'CLOSED', ...over },
          history: [
            entry('5', { event: 'REQUEST_STATUS_CHANGED', from: 'SENT', to: 'CLOSED' }),
            ...left,
          ],
        });
        answers[OPEN] =
          when === 'after that' ? refused({ status: 'SENT', ...over, history: left }) : closed;
        await pass(1_000);
        await pass(2_000);
        expect(text()).toContain(words.sending.done.sent);
        // The page asks again until the email has left.
        answers[OPEN] = closed;
        await pass(2_000);
        expect(text()).toContain('Closed');
        expect(text()).not.toContain(words.sending.done.ended);
      },
    );

    it('that comes to an open page takes over nothing from the first sending', async () => {
      const first = { ...sending, version: 0 };
      const ready = (more: object = {}) =>
        one({ status: 'READY_TO_SEND', signedForm: SIGNED_FORM, sending: first, ...more });
      const urgent = () =>
        screen.getByRole<HTMLInputElement>('checkbox', { name: 'Mark it as urgent' });
      answers[OPEN] = ready();
      await open('/requests/one');
      fireEvent.click(urgent());
      answers[`POST practices/${PRACTICE}/requests/one/send`] = () => {
        const pending = { by: 'Kim', address: sending.address, millisecondsLeft: 9_000 };
        answers[OPEN] = ready({ sending: { ...first, version: 1, urgent: true, pending } });
        return nothing();
      };
      await press('Send the Request');
      answers[`POST practices/${PRACTICE}/requests/one/undo`] = () => {
        answers[OPEN] = ready({ sending: { ...first, version: 2, urgent: true } });
        return nothing();
      };
      await press('Undo');
      expect(text()).toContain(words.sending.done.undone);
      expect(urgent().checked).toBe(true);
      // Somebody else sent it, and the Old Practice refused it.
      answers[OPEN] = refused();
      answers[`POST practices/${PRACTICE}/requests/one/send`] = problem(409, 'request-changed');
      await press('Send the Request');
      expect(text()).toContain(words.sending.helpAgain);
      expect(urgent().checked).toBe(false);
      expect(text()).not.toContain(words.sending.done.undone);
      expect(text()).not.toContain(words.sending.done.undoneAgain);
    });

    it('that is there when the page loads after "Undo" says nothing about that one', async () => {
      const pending = { by: 'Kim', address: sending.address, millisecondsLeft: 9_000 };
      answers[OPEN] = one({
        status: 'READY_TO_SEND',
        signedForm: SIGNED_FORM,
        sending: { ...sending, version: 1, pending },
      });
      await open('/requests/one');
      // It was undone, sent by somebody else and refused before the page asked again.
      answers[`POST practices/${PRACTICE}/requests/one/undo`] = () => {
        answers[OPEN] = refused();
        return nothing();
      };
      await press('Undo');
      expect(text()).toContain(words.sending.helpAgain);
      expect(text()).not.toContain(words.sending.done.undone);
      expect(text()).not.toContain(words.sending.done.undoneAgain);
    });

    it('that needs a new signature leads to a new form, because nothing is corrected', async () => {
      answers[OPEN] = refused({ sending: { ...sending, missing: ['NEW_SIGNATURE'] } });
      await open('/requests/one');
      expect(screen.queryByRole('link', { name: words.missing.toCorrected })).toBeNull();
      expect(screen.getByRole('link', { name: said.new }).getAttribute('href')).toBe(
        '/prepare/pack-of-one/another',
      );
    });

    it('is in the History without what was written', async () => {
      const change = {
        ...{ event: 'REQUEST_STATUS_CHANGED', actor: 'VISITOR', name: undefined },
        ...{ from: 'OPENED', to: 'REFUSED' },
      };
      answers[OPEN] = refused({
        history: [
          entry('2', { ...change, answer: 'INVENTED_LATER' }),
          entry('1', { ...change, answer: 'CANNOT_SEND' }),
        ],
      });
      await open('/requests/one');
      expect(text()).toContain(
        'The Old Practice answered "Can\'t send this". The status changed from "Opened" to "Refused".',
      );
      expect(text()).not.toContain('INVENTED');
    });
  });

  describe('and the form to sign', () => {
    const UNDER_18 = "This patient is under 18. Follow your clinic's rules about who can sign.";

    it.each([
      ['a child who signs alone', '2015-04-03', false, true],
      ['a child for whom somebody else signs', '2015-04-03', true, false],
      ['an adult', '1961-04-03', false, false],
    ])('reminds of the rules only for %s', async (_, dateOfBirth, someoneElseSigns, reminds) => {
      answers[OPEN] = one({ status: 'WAITING_FOR_SIGNATURE', dateOfBirth, someoneElseSigns });
      await open('/requests/one');
      expect(text().includes(UNDER_18)).toBe(reminds);
      // Nothing is held up.
      expect(screen.getByRole('button', { name: 'Practice tablet' })).toBeTruthy();
    });

    /** The computer of the tests is in UTC. */
    it.each([
      ['is later', 'Australia/Sydney', '2026-12-26T13:30:00Z', '2008-12-27', false],
      ['is earlier', 'Pacific/Honolulu', '2026-12-26T05:00:00Z', '2008-12-26', true],
    ])(
      'counts the birthday where the practice is, when the day there %s',
      async (_, timeZone, now, dateOfBirth, reminds) => {
        vi.setSystemTime(now);
        expect(new Date().getDate()).toBe(26);
        const session = { role: 'STAFF', state: 'SIGNED_IN', practice: PRACTICE, email: EMAIL };
        answers['GET session'] = () =>
          Response.json({
            ...{ ...session, ...MODE, timeZone },
            ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
          });
        answers[OPEN] = one({
          ...{ status: 'WAITING_FOR_SIGNATURE', dateOfBirth },
          someoneElseSigns: false,
        });
        await open('/requests/one');
        expect(text().includes(UNDER_18)).toBe(reminds);
      },
    );

    const FORM = `GET practices/${PRACTICE}/signing-packs/pack-of-one/form`;
    const CODE = `POST practices/${PRACTICE}/signing-packs/pack-of-one/form/code`;
    const ADDRESS = 'https://secure.example/#form=invented';
    const stage =
      (name: string, more: object = {}) =>
      () =>
        Response.json({
          ...{ form: 'own', device: 'TABLET', stage: name, secondsLeft: null, correction: null },
          ...more,
        });
    const code =
      (address = ADDRESS, secondsLeft = 600) =>
      () =>
        Response.json({ form: 'own', address, secondsLeft });
    const picture = () => screen.queryByRole('img')?.innerHTML;

    beforeEach(() => {
      answers[OPEN] = one({ status: 'WAITING_FOR_SIGNATURE' });
      answers[FORM] = stage('NOT_OPEN');
      answers[CODE] = code();
      answers[`GET practices/${PRACTICE}/requests/one/paper-form`] = () => Response.json(scanIn());
    });

    async function show() {
      await open('/requests/one');
      const endsAt = Date.now() + 600_000;
      answers[FORM] = () =>
        stage('CODE_SHOWN', { secondsLeft: Math.floor((endsAt - Date.now()) / 1000) })();
      await press('Practice tablet');
    }

    it.each(['entry-rejected', 'entry-twice'] as const)(
      'has no code until Staff correct its Old Practices: %s',
      async (why) => {
        answers[CODE] = problem(409, why);
        await open('/requests/one');
        await press('Practice tablet');
        expect(text()).toContain(words.signing.refused[why]);
        expect(picture()).toBeUndefined();
      },
    );

    it('begins with a code that only this page has', async () => {
      await show();
      const shown = picture();
      expect(shown).toContain('<path');
      const same = render(
        <QrCode
          text={ADDRESS}
          label={words.signing.code.replace('{{device}}', words.signing.device.TABLET)}
        />,
      );
      expect(same.container.querySelector('svg')?.innerHTML).toBe(shown);
      same.unmount();
      expect(asked.find(({ what }) => what === CODE)?.body).toEqual({
        ...{ typedBy: EMAIL, device: 'TABLET' },
      });
      expect(text()).toContain('It works for 10 more minutes at most.');
      expect(
        document.body.innerHTML +
          window.location.href +
          JSON.stringify(sessionStorage) +
          JSON.stringify(localStorage),
      ).not.toContain('#form=');
      await pass(9 * 60_000);
      expect(text()).toContain('It works for 1 more minute at most.');

      // Its end also comes without the server.
      answers[FORM] = unreachable;
      await pass(60_000);
      expect(picture()).toBeUndefined();
      expect(text()).toContain('Nobody scanned the code for the tablet in time.');
    });

    it('says how far it got', async () => {
      await show();
      for (const [name, words] of [
        ['OPENED', 'It waits for the date of birth.'],
        ['READING', 'somebody is reading it'],
        ['LOCKED', 'too many wrong dates of birth'],
      ] as const) {
        answers[FORM] = stage(name);
        await pass(5000);
        expect(picture()).toBeUndefined();
        expect(text()).toContain(words);
      }
      // Nobody waits now, so it asks less often.
      const before = times(FORM);
      await pass(25_000);
      expect(times(FORM)).toBe(before);
      await pass(5000);
      expect(times(FORM)).toBe(before + 1);
      answers[FORM] = stage('LATER');
      await pass(30_000);
      expect(text()).not.toContain('LATER');
    });

    it('leads to what was signed, without another press', async () => {
      await show();
      screen.getByRole('button', { name: 'Practice tablet' }).focus();
      answers[FORM] = stage('SIGNED');
      answers[OPEN] = unreachable;
      await pass(5000);
      expect(text()).toContain('The form is signed.');
      expect(heading()).toBe('Request');
      answers[OPEN] = one({
        ...{ status: 'READY_TO_SEND', signedForm: SIGNED_FORM },
        history: [
          entry('signed', {
            ...{ event: 'SIGNING_FINISHED', method: 'DRAWN', actor: 'VISITOR', device: 'TABLET' },
            signedBy: 'PATIENT',
          }),
          entry('newest', { event: 'SIGNING_PACK_PREPARED' }),
        ],
      });
      await pass(30_000);
      expect(screen.getByRole('status').textContent).toBe('The form is signed.');
      expect(screen.queryByRole('button', { name: /code|Practice tablet/ })).toBeNull();
      expect(document.activeElement?.textContent).toBe('Save the signed form');
      expect(text()).toContain(
        'The patient signed the form on the tablet, with a drawn signature.',
      );
      expect(pages().size).toBe(1);
      const before = times(FORM);
      await pass(60_000);
      expect(times(FORM)).toBe(before);
    });

    it('takes the code away that another page has replaced', async () => {
      await show();
      await pass(20_000);
      answers[FORM] = stage('CODE_SHOWN', { form: 'other', secondsLeft: 580 });
      await pass(5000);
      expect(picture()).toBeUndefined();
      expect(text()).toContain('A code for the tablet was shown already');
    });

    it('keeps its own code when the answer took long or the clock was set', async () => {
      await open('/requests/one');
      answers[FORM] = stage('CODE_SHOWN', { secondsLeft: 600 });
      answers[CODE] = () =>
        new Promise((resolve) => {
          setTimeout(() => {
            resolve(code()());
          }, 12_000);
        });
      await press('Practice tablet');
      await pass(12_000);
      expect(picture()).toBeDefined();
      vi.setSystemTime(Date.now() + 3_600_000);
      await pass(1000);
      expect(picture()).toBeDefined();
      await pass(4000);
      expect(picture()).toBeDefined();
      expect(text()).toContain('It works for 10 more minutes at most.');
    });

    it.each<[string, Answer, RegExp]>([
      ['is suspended', problem(403, 'practice-suspended'), /because your practice is susp/],
      ['has no such Request', problem(404, 'not-found'), /wasn't found in your practice/],
    ])('takes the code away and says why when the practice %s', async (_, answer, words) => {
      await show();
      expect(picture()).toBeDefined();
      answers[FORM] = answer;
      await pass(5000);
      expect(picture()).toBeUndefined();
      expect(reason()).toMatch(words);
      answers[FORM] = stage('OPENED');
      await pass(30_000);
      expect(reason()).toBe('');
      expect(text()).toContain('It waits for the date of birth.');
    });

    it('goes on asking soon after a failure, and says when that may be old', async () => {
      await show();
      const working = answers[FORM];
      const before = times(FORM);
      answers[FORM] = unreachable;
      await pass(10_000);
      expect(times(FORM)).toBe(before + 2);
      expect(text()).not.toContain("The server doesn't answer");
      await pass(5000);
      expect(text()).toContain("The server doesn't answer");
      expect(picture()).toBeDefined();
      answers[FORM] = working ?? unreachable;
      await pass(5000);
      expect(text()).not.toContain("The server doesn't answer");
    });

    it('leaves the rest of the page as it was', async () => {
      answers['GET session'] = as('PRACTICE_ADMIN');
      await show();
      expect(picture()).toBeDefined();
      expect(document.querySelector('dialog, [inert], [aria-modal]')).toBeNull();
      expect(text()).toContain('Zoë Invented');
      await press('Show who opened this Request');
      expect(document.activeElement?.textContent).toBe('Viewed by');
      expect(picture()).toBeDefined();
    });

    it('never puts an older answer over a new code', async () => {
      await open('/requests/one');
      let late: (answer: Response) => void = () => undefined;
      answers[FORM] = () =>
        new Promise((resolve) => {
          late = resolve;
        });
      await pass(30_000);
      answers[FORM] = stage('CODE_SHOWN', { secondsLeft: 600 });
      await press('Practice tablet');
      late(stage('TIMED_OUT')());
      await pass(0);
      expect(picture()).toBeDefined();
      expect(text()).not.toContain('nobody used it');
    });

    it('says what the patient wants corrected', async () => {
      answers[FORM] = stage('NOT_OPEN', { correction: 'DATE_OF_BIRTH' });
      await open('/requests/one');
      expect(text()).toContain("Whoever read the form says that the date of birth isn't right.");
      expect(screen.getByRole('link', { name: 'Correct the details' }).getAttribute('href')).toBe(
        '/prepare/pack-of-one',
      );
      answers[FORM] = stage('NOT_OPEN', { correction: 'LATER' });
      await pass(30_000);
      expect(text()).toContain("Whoever read the form says that something isn't right.");
    });

    it.each<[string, Answer, RegExp]>([
      ['nobody checked it', problem(403, 'practice-not-checked'), /nobody has checked your prac/],
      ['it is suspended', problem(403, 'practice-suspended'), /because your practice is susp/],
      ['it is signed', problem(409, 'pack-signed'), /is signed already/],
      ['it has ended', problem(409, 'pack-ended'), /has ended/],
      ['the server is unreachable', unreachable, /didn't answer/],
      [
        'there were too many',
        () =>
          Response.json(
            { status: 429, code: 'code-limit', nextAt: '2026-12-24T01:00:00Z' },
            { status: 429 },
          ),
        /at 12:00\s?pm on 24 December/,
      ],
    ])('says why there is no code when %s', async (_, answer, words) => {
      answers[CODE] = answer;
      await open('/requests/one');
      await press('Practice tablet');
      expect(reason()).toMatch(words);
      expect(picture()).toBeUndefined();
    });

    const buttons = () =>
      screen
        .getAllByRole('button', { name: /code|tablet|phone|wait/i })
        .map((one) => one.textContent);

    it('is shown for a personal phone in the same way', async () => {
      await open('/requests/one');
      expect(buttons()).toEqual(['Practice tablet', 'Personal phone']);
      const arrived: ((answer: Response) => void)[] = [];
      answers[CODE] = () =>
        new Promise((resolve) => {
          arrived.push(resolve);
        });
      answers[FORM] = stage('CODE_SHOWN', { device: 'PHONE', secondsLeft: 600 });
      await press('Personal phone');
      expect(buttons()).toEqual(['Practice tablet', 'Please wait']);
      await press('Practice tablet');
      expect(asked.filter(({ what }) => what === CODE).map(({ body }) => body)).toEqual([
        { typedBy: EMAIL, device: 'PHONE' },
      ]);
      arrived[0]?.(code()());
      await pass(0);
      expect(picture()).toBeDefined();
      expect(screen.getByRole('img').getAttribute('aria-label')).toBe(
        'QR code that opens the form on a personal phone',
      );
      expect(text()).toContain(
        'Ask whoever signs to scan this code with the camera of their phone.',
      );
      expect(buttons()).toEqual(['Practice tablet', 'Personal phone']);
      expect(text()).toContain('A new code for either device ends the last one.');
      answers[FORM] = stage('READING', { device: 'PHONE' });
      await pass(5000);
      expect(text()).toContain('The form is open on a personal phone, and somebody is');
      expect(text()).toContain('closes the form that is open on a personal phone.');

      // Staff change the device.
      answers[CODE] = code();
      answers[FORM] = stage('CODE_SHOWN', { secondsLeft: 600 });
      await press('Practice tablet');
      expect(text()).toContain('Scan this code with the camera of the tablet.');
      answers[FORM] = stage('CLOSED', { device: 'LATER' });
      await pass(5000);
      expect(text()).toContain('The form was closed on another device without a signature.');
      expect(buttons()).toEqual(['Practice tablet', 'Personal phone']);
    });

    it.each(['CODE_SHOWN', 'CODE_TOO_OLD', 'LOCKED', 'TIMED_OUT', 'CLOSED', 'OPENED', 'READING'])(
      'names the device and only buttons that are there: %s',
      async (name) => {
        const labels = Object.values(words.signing.show);
        for (const [device, inText] of [
          ['TABLET', words.signing.device.TABLET],
          ['PHONE', words.signing.device.PHONE],
        ] as const) {
          answers[FORM] = stage(name, { device });
          await open('/requests/one');
          expect(buttons()).toEqual(labels);
          const said = screen
            .getAllByText((_, one) => one?.tagName === 'P' && one.textContent.includes(inText))
            .map((one) => one.textContent);
          expect(said.length).toBeGreaterThan(0);
          const quoted = [...text().matchAll(/"([^"]+)"/g)].map(([, label]) => label);
          expect(labels).toEqual(expect.arrayContaining(quoted));
          // Which one is for whom, whatever was chosen before.
          expect(text()).toContain(words.signing.which);
          // A code is ended by the next one, and so is an open form.
          expect(text().includes('A new code for either device')).toBe(
            ['CODE_SHOWN', 'OPENED', 'READING'].includes(name),
          );
          cleanup();
        }
      },
    );

    it('says that the page is old when the server does not understand it', async () => {
      answers[CODE] = problem(400, 'bad-request');
      await open('/requests/one');
      await press('Personal phone');
      expect(reason()).toBe(words.signing.refused['page-old']);
      expect(reason()).not.toContain("didn't answer");
    });

    describe('by email', () => {
      const SEND = `POST practices/${PRACTICE}/signing-packs/pack-of-one/form/email`;
      const ADDRESS_FIELD = 'Email address of whoever signs';
      const emailed = (more: object = {}) => ({
        ...{ form: 'link-one', by: 'Lee Invented' },
        ...{ at: '2026-12-23T13:30:00Z', until: '2027-01-06', endsSoon: false },
        ...{ state: 'SENT', problem: null },
        ...more,
      });
      const mailed = (more?: object, correction: string | null = null) =>
        stage('NOT_OPEN', { canEmail: true, emailed: more, correction });
      const lastEmail = (more: object = {}) => ({
        ...{ form: 'link-one', address: 'signer@patient.example', isOffered: true },
        ...more,
      });
      /** The address comes only with this, because it is recorded who sees it. */
      const waiting = (more: object = {}) =>
        one({
          ...{ status: 'WAITING_FOR_SIGNATURE', email: 'zoe@patient.example' },
          ...{ someoneElseSigns: false, ...more },
        });
      const says = () => text().replace(/\s/g, ' ');
      beforeEach(() => {
        answers[OPEN] = waiting();
        answers[FORM] = mailed();
      });

      it('is not offered where no form can be emailed', async () => {
        answers[FORM] = stage('NOT_OPEN', { canEmail: false });
        await open('/requests/one');
        expect(screen.queryByRole('button', { name: 'Email the form' })).toBeNull();
        expect(text()).not.toContain(words.emailForm.phone);
      });

      it('goes to the patient, and then says how it stands', async () => {
        await open('/requests/one');
        expect(valueOf(ADDRESS_FIELD)).toBe('zoe@patient.example');
        expect(says()).toContain(words.emailForm.phone);
        expect(says()).toContain(words.emailForm.notChecked);
        expect(says()).not.toContain(words.emailForm.endsLink);
        answers[SEND] = () => {
          answers[FORM] = mailed(emailed());
          answers[OPEN] = waiting({ lastEmail: lastEmail({ address: 'zoe@patient.example' }) });
          return new Response(null, { status: 204 });
        };
        const before = times(OPEN);
        await press('Email the form');
        expect(bodies(SEND)).toEqual([{ typedBy: EMAIL, address: 'zoe@patient.example' }]);
        // Once more, for the address and the History, as the same page.
        expect(times(OPEN)).toBe(before + 1);
        expect(new Set(bodies(OPEN).map((body) => body.page)).size).toBe(1);
        expect(says()).toContain('The form is on its way by email.');
        expect(says()).toContain(
          'Emailed to zoe@patient.example by Lee Invented, 24 December 2026, 12:30 am. The link works until 6 January 2027.',
        );
        expect(says()).toContain(words.emailForm.endsLink);
        // The codes stay as they were.
        expect(buttons()).toEqual(['Practice tablet', 'Personal phone']);
        await press('Email the form');
        expect(bodies(SEND)[1]).toEqual({
          ...{ typedBy: EMAIL, address: 'zoe@patient.example', seen: 'link-one' },
        });
      });

      it('begins empty when somebody else signs', async () => {
        answers[OPEN] = waiting({ someoneElseSigns: true });
        await open('/requests/one');
        expect(valueOf(ADDRESS_FIELD)).toBe('');
        answers[FORM] = mailed(emailed());
        answers[OPEN] = waiting({ someoneElseSigns: true, lastEmail: lastEmail() });
        await pass(30_000);
        expect(valueOf(ADDRESS_FIELD)).toBe('signer@patient.example');
      });

      it.each<[string, object, object, string]>([
        ['everything is as it was', {}, {}, 'signer@patient.example'],
        ['it came back', { problem: 'RETURNED' }, {}, 'zoe@patient.example'],
        ['the patient has another one', {}, { isOffered: false }, 'zoe@patient.example'],
      ])('offers the last address only while it fits: %s', async (_, more, last, expected) => {
        answers[FORM] = mailed(emailed(more));
        answers[OPEN] = waiting({ lastEmail: lastEmail(last) });
        await open('/requests/one');
        expect(valueOf(ADDRESS_FIELD)).toBe(expected);
        // It still says where it went.
        expect(says()).toContain('Emailed to signer@patient.example by Lee Invented');
        cleanup();
        answers[OPEN] = waiting({ someoneElseSigns: true, lastEmail: lastEmail(last) });
        await open('/requests/one');
        expect(valueOf(ADDRESS_FIELD)).toBe(
          expected === 'zoe@patient.example' ? '' : 'signer@patient.example',
        );
      });

      it('asks once for an address that it does not get, and keeps what was sent', async () => {
        await open('/requests/one');
        type(ADDRESS_FIELD, 'other@patient.example');
        answers[SEND] = () => {
          answers[FORM] = mailed(emailed());
          answers[OPEN] = unreachable;
          return new Response(null, { status: 204 });
        };
        const before = times(OPEN);
        await press('Email the form');
        await pass(60_000);
        expect(times(OPEN)).toBe(before + 1);
        expect(says()).toContain('Emailed by Lee Invented, 24 December 2026, 12:30 am.');
        expect(says()).not.toContain('Emailed to');
        expect(valueOf(ADDRESS_FIELD)).toBe('other@patient.example');
      });

      it('keeps what is typed while the page asks how it stands', async () => {
        await open('/requests/one');
        type(ADDRESS_FIELD, 'other@patient');
        answers[FORM] = mailed(emailed());
        answers[OPEN] = waiting({ lastEmail: lastEmail() });
        await pass(30_000);
        expect(valueOf(ADDRESS_FIELD)).toBe('other@patient');
        answers[SEND] = problem(422, 'email-wrong');
        await press('Email the form');
        const field = screen.getByLabelText(ADDRESS_FIELD);
        expect(document.activeElement).toBe(field);
        expect(
          document.getElementById(field.getAttribute('aria-describedby') ?? '')?.textContent,
        ).toBe('This is not a complete email address.');
        expect(valueOf(ADDRESS_FIELD)).toBe('other@patient');
      });

      it.each<[string, object, string[]]>([
        ['is open', { state: 'OPENED' }, ['the right date of birth. It isn', '6 January 2027']],
        [
          'ends soon',
          { endsSoon: true },
          [words.emailForm.endsSoon, 'The link works until 6 January 2027.'],
        ],
        [
          'is open and ends soon',
          { endsSoon: true, state: 'OPENED' },
          [words.emailForm.endsSoon, 'the right date of birth. It isn'],
        ],
        ['opens nothing', { state: 'BLOCKED' }, [words.emailForm.state.BLOCKED]],
        ['ended with a reset', { state: 'ACCESS_ENDED' }, [words.emailForm.state.ACCESS_ENDED]],
        ['perhaps never left', { problem: 'UNCLEAR' }, [words.emailForm.problem.UNCLEAR]],
        ['was too late', { problem: 'TOO_LATE' }, [words.emailForm.problem.TOO_LATE]],
        ['was refused', { problem: 'MARKED_BEFORE' }, [words.emailForm.problem.MARKED_BEFORE]],
        ['is locked', { state: 'LOCKED' }, [words.emailForm.state.LOCKED]],
        ['was sent back', { state: 'RETURNED' }, [words.emailForm.state.RETURNED_BEFORE]],
        ['was changed', { state: 'CHANGED' }, [words.emailForm.state.CHANGED]],
        ['is over', { state: 'ENDED' }, [words.emailForm.state.ENDED]],
        ['came back', { problem: 'RETURNED' }, [words.emailForm.problem.RETURNED]],
        ['was marked', { problem: 'COMPLAINT' }, [words.emailForm.problem.COMPLAINT]],
        ['has no name', { by: null }, ['by somebody in your practice, 24 December']],
        ['is unknown here', { state: 'LATER', problem: 'LATER' }, ['Emailed to signer@']],
      ])('says when it %s', async (_, more, expected) => {
        answers[FORM] = mailed(emailed(more));
        answers[OPEN] = waiting({ lastEmail: lastEmail() });
        await open('/requests/one');
        expected.forEach((one) => {
          expect(says()).toContain(one);
        });
        expect(says()).not.toContain('LATER');
      });

      it('asks for a correction only as long as one is needed', async () => {
        answers[FORM] = mailed(emailed({ state: 'RETURNED' }), 'NAME');
        answers[OPEN] = waiting({ lastEmail: lastEmail() });
        await open('/requests/one');
        expect(says()).toContain(words.emailForm.state.RETURNED);
        answers[FORM] = mailed(emailed({ state: 'RETURNED' }));
        await pass(30_000);
        expect(says()).not.toContain('Correct the details first');
        expect(says()).toContain(words.emailForm.state.RETURNED_BEFORE);
      });

      it.each<[string, Answer, RegExp]>([
        ['it went out meanwhile', problem(409, 'form-email-changed'), /^No second email was sent/],
        ['it was spam there', problem(409, 'form-email-refused'), /marked an email of your pract/],
        ['nobody checked the practice', problem(403, 'practice-not-checked'), /checked your prac/],
        ['it is signed', problem(409, 'pack-signed'), /is signed already/],
        ['a clinic was refused', problem(409, 'entry-rejected'), /couldn't accept a clinic/],
        ['the page is old', problem(400, 'bad-request'), /from before an update/],
        ['the server is unreachable', unreachable, /didn't answer/],
        [
          'there were too many',
          () =>
            Response.json(
              { status: 429, code: 'form-email-limit', nextAt: '2026-12-24T01:00:00Z' },
              { status: 429 },
            ),
          /at 12:00\s?pm on 24 December/,
        ],
      ])('says why nothing left when %s, and looks again', async (_, answer, expected) => {
        await open('/requests/one');
        type(ADDRESS_FIELD, 'other@patient.example');
        answers[SEND] = answer;
        const before = times(FORM);
        answers[FORM] = mailed(emailed({ form: 'link-two' }));
        answers[OPEN] = waiting({ lastEmail: lastEmail({ form: 'link-two' }) });
        await press('Email the form');
        expect(reason()).toMatch(expected);
        expect(times(FORM)).toBe(before + 1);
        expect(says()).toContain('Emailed to signer@patient.example');
        // What was typed can be sent again.
        expect(valueOf(ADDRESS_FIELD)).toBe('other@patient.example');
      });

      it('is seen as signed at once, though no code was used', async () => {
        await open('/requests/one');
        answers[OPEN] = one({ status: 'READY_TO_SEND' });
        const before = times(OPEN);
        answers[FORM] = mailed(emailed({ state: 'SIGNED' }));
        await pass(30_000);
        expect(times(OPEN)).toBe(before + 1);
        expect(screen.queryByRole('button', { name: 'Email the form' })).toBeNull();
      });

      it('is sent once, however often it is pressed', async () => {
        await open('/requests/one');
        answers[SEND] = () => new Promise(() => undefined);
        await press('Email the form');
        fireEvent.submit(screen.getByLabelText(ADDRESS_FIELD));
        await pass(0);
        expect(times(SEND)).toBe(1);
      });

      it('stays while a code is shown', async () => {
        answers[FORM] = mailed(emailed());
        answers[OPEN] = waiting({ lastEmail: lastEmail() });
        await open('/requests/one');
        answers[FORM] = stage('CODE_SHOWN', {
          ...{ secondsLeft: 600, canEmail: true, emailed: emailed() },
        });
        await press('Practice tablet');
        expect(picture()).toBeDefined();
        expect(says()).toContain('Emailed to signer@patient.example');
      });
    });

    it('is right after another screen, and its code is gone', async () => {
      await show();
      expect(picture()).toBeDefined();
      await follow('All requests');
      expect(heading()).toBe('All requests');
      const before = times(FORM);
      await pass(60_000);
      expect(times(FORM)).toBe(before);
      answers[FORM] = stage('READING');
      await act(async () => {
        window.history.back();
        await vi.advanceTimersByTimeAsync(100);
      });
      expect(heading()).toBe('Request');
      expect(text()).toContain('The form is open on the tablet, and somebody is reading it.');
      expect(picture()).toBeUndefined();
      expect(text()).not.toContain('It works for');
    });

    it.each<[string, () => Event, EventTarget]>([
      ['the network', () => new Event('online'), window],
      ['somebody', () => new Event('visibilitychange'), document],
    ])('asks again after a question that was lost when %s comes back', async (_, event, place) => {
      await show();
      const arrived: ((answer: Response) => void)[] = [];
      answers[FORM] = () =>
        new Promise((resolve) => {
          arrived.push(resolve);
        });
      await pass(5000);
      const before = times(FORM);
      fireEvent(place as Window, event());
      await pass(1000);
      expect(times(FORM)).toBe(before);
      answers[FORM] = stage('READING');
      arrived[0]?.(stage('OPENED')());
      await pass(0);
      expect(times(FORM)).toBe(before + 1);
      expect(text()).toContain('somebody is reading it');
      await pass(4999);
      expect(times(FORM)).toBe(before + 1);
    });

    describe('while nobody looks', () => {
      let visibility: DocumentVisibilityState;
      const look = async (state: DocumentVisibilityState) => {
        visibility = state;
        fireEvent(document, new Event('visibilitychange'));
        await pass(0);
      };
      beforeEach(() => {
        visibility = 'visible';
        vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility);
      });
      afterEach(() => {
        vi.restoreAllMocks();
      });

      it('asks nothing, and is right again at once afterwards', async () => {
        await show();
        await look('hidden');
        const before = times(FORM);
        await pass(300_000);
        expect(times(FORM)).toBe(before);
        answers[FORM] = stage('READING');
        await look('visible');
        expect(times(FORM)).toBe(before + 1);
        expect(text()).toContain('somebody is reading it');
        await pass(5000);
        expect(times(FORM)).toBe(before + 2);
      });

      it('asks nothing more after an answer that was on its way', async () => {
        await show();
        const arrived: ((answer: Response) => void)[] = [];
        answers[FORM] = () =>
          new Promise((resolve) => {
            arrived.push(resolve);
          });
        await pass(5000);
        await look('hidden');
        const before = times(FORM);
        arrived[0]?.(stage('OPENED')());
        await pass(60_000);
        expect(times(FORM)).toBe(before);
      });
    });

    it('is right again as soon as the network is back', async () => {
      await open('/requests/one');
      answers[FORM] = unreachable;
      await pass(30_000);
      answers[FORM] = stage('OPENED', { device: 'PHONE' });
      fireEvent(window, new Event('online'));
      await pass(0);
      expect(text()).toContain('The form is open on a personal phone. It waits');
    });

    it('leads to the sign-in when the session has ended', async () => {
      await open('/requests/one');
      answers['GET session'] = signedOut;
      answers[CODE] = signedOut;
      await press('Practice tablet');
      await pass(0);
      expect(heading()).toBe('Sign in');
    });

    it('is only there while the Request waits for a signature', async () => {
      answers[OPEN] = one({ status: 'READY_TO_SEND' });
      await open('/requests/one');
      expect(screen.queryByRole('button', { name: 'Practice tablet' })).toBeNull();
      expect(times(FORM)).toBe(0);
    });
  });

  it('never stay for whoever signs in next', async () => {
    await open('/requests/one');
    expect(text()).toContain('Zoë Invented');
    answers['GET session'] = as('STAFF', 'lee@clinic.example');
    answers[OPEN] = never;
    await pass(3000);
    expect(text()).not.toContain('Zoë Invented');
    expect(bodies(OPEN).at(-1)).toMatchObject({ openedBy: 'lee@clinic.example' });
  });

  const signedOutFrom = (what: string) => {
    answers['GET session'] = signedOut;
    answers[what] = problem(404, 'not-found');
  };

  it.each<[string, () => Promise<void>]>([
    [
      'listing them',
      async () => {
        await open('/');
        signedOutFrom(LIST);
        await follow('All requests');
      },
    ],
    [
      'listing more',
      async () => {
        answers[LIST] = list([row('a')], NEXT);
        await open('/requests');
        signedOutFrom(LIST);
        await press('Show more Requests');
      },
    ],
    [
      'opening one',
      async () => {
        answers[LIST] = list([row('one')]);
        await open('/requests');
        signedOutFrom(OPEN);
        await follow('Zoë one');
      },
    ],
    [
      'reading its History',
      async () => {
        answers[OPEN] = one({ moreHistory: true });
        await open('/requests/one');
        signedOutFrom(EARLIER);
        await press('Show earlier entries');
      },
    ],
    [
      'reading who opened it',
      async () => {
        answers['GET session'] = as('PRACTICE_ADMIN');
        await open('/requests/one');
        signedOutFrom(VIEWED);
        await press('Show who opened this Request');
      },
    ],
  ])('lead to the sign-in when the session has ended while %s', async (_, act) => {
    await act();
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  it('are not said to be missing when somebody else is signed in', async () => {
    answers[LIST] = list([row('one')]);
    await open('/requests');
    const theirs = as('STAFF', 'lee@clinic.example');
    answers['GET session'] = theirs;
    answers[OPEN] = () => {
      const isTheirs = bodies(OPEN).at(-1) as { openedBy?: string };
      return isTheirs.openedBy === EMAIL ? problem(404, 'not-found')() : one()();
    };
    await follow('Zoë one');
    await pass(0);
    expect(text()).toContain('Zoë Invented');
    expect(reason()).toBe('');
    expect(bodies(OPEN).at(-1)).toMatchObject({ openedBy: 'lee@clinic.example' });
  });

  it('can be asked for again when the same person is still there', async () => {
    answers['GET session'] = as('PRACTICE_ADMIN');
    answers[LIST] = problem(404, 'not-found');
    await open('/requests');
    const before = times(LIST);
    await pass(1000);
    expect(times(LIST)).toBe(before);
    expect(reason()).toMatch(/server didn't answer/);
    expect(text()).not.toContain('Loading');
    answers[LIST] = list([row('one')]);
    await press('Try again');
    expect(document.activeElement?.textContent).toBe('Zoë one');

    // The session was replaced by another one of the same person.
    answers[OPEN] = () => {
      answers[OPEN] = one();
      return signedOut();
    };
    await follow('Zoë one');
    await pass(0);
    expect(text()).toContain('Zoë Invented');
    expect(text()).not.toContain('Loading');
  });

  it('give the focus to the heading when there is no new row', async () => {
    answers[LIST] = unreachable;
    await open('/requests');
    answers[LIST] = list([]);
    screen.getByRole('button', { name: 'Try again' }).focus();
    await press('Try again');
    expect(document.activeElement?.textContent).toBe('All requests');
    cleanup();

    answers[LIST] = unreachable;
    await open('/requests');
    answers[LIST] = problem(403, 'practice-suspended');
    screen.getByRole('button', { name: 'Try again' }).focus();
    await press('Try again');
    expect(document.activeElement?.textContent).toBe('All requests');
    cleanup();

    answers[OPEN] = unreachable;
    await open('/requests/one');
    answers[OPEN] = one();
    screen.getByRole('button', { name: 'Try again' }).focus();
    await press('Try again');
    expect(text()).toContain('Zoë Invented');
    expect(document.activeElement?.textContent).toBe('Request');
  });

  it('are another opening when the browser brings back the whole page', async () => {
    await open('/requests/one');
    startOpenedPage();
    expect(pages().size).toBe(1);
    const before = times(OPEN);
    answers[OPEN] = one({ patient: 'Zoë Newer' });
    const back = new Event('pageshow');
    Object.defineProperty(back, 'persisted', { value: true });
    fireEvent(window, back);
    // Until the server says who is signed in, nothing is shown.
    expect(text()).not.toContain('Zoë');
    await pass(0);
    expect(text()).toContain('Zoë Newer');
    expect(times(OPEN)).toBeGreaterThan(before);
    expect(pages().size).toBe(2);
    expect(bodies(OPEN).at(-1)?.page).not.toBe(bodies(OPEN)[0]?.page);
  });

  it('that a later server knows are shown without a word for their status', async () => {
    const later = { status: 'LATER' };
    answers[LIST] = list([row('a', later), row('b', { status: null }), row('c')]);
    await open('/requests');
    expect(rows()).toHaveLength(3);
    expect(rows()[0]).toContain('Another status');
    expect(rows()[1]).toContain('Another status');
    await open('/requests/finished');
    cleanup();
    answers[OPEN] = one({ status: 'CLOSED', closedReason: 'LATER' });
    await open('/requests/one');
    expect(text()).toContain('Closed');
    expect(text()).not.toContain('LATER');
  });

  it('are at the same place after one was opened', async () => {
    const THIRD = { ...NEXT, id: 'c' };
    const part = (more: object = {}) => {
      const { after } = bodies(LIST).at(-1) as unknown as { after?: { id: string } };
      return after === undefined
        ? list([row('a'), row('b', more)], NEXT)()
        : after.id === 'b'
          ? list([row('c')], THIRD)()
          : list([row('d')])();
    };
    answers[LIST] = () => part();
    await open('/requests');
    await press('Show more Requests');
    expect(rows()).toHaveLength(3);
    answers[`POST practices/${PRACTICE}/requests/b/open`] = one();
    await follow('Zoë b');
    expect(heading()).toBe('Request');
    answers[LIST] = () => part({ status: 'OPENED' });
    await follow('All requests');
    await pass(0);
    // Everything was asked for again, but not more than was there.
    expect(rows()).toHaveLength(3);
    expect(rows()[1]).toContain('Opened');
    expect(document.activeElement?.textContent).toBe('Zoë b');
    expect(screen.getByRole('button', { name: 'Show more Requests' })).toBeTruthy();
    expect(JSON.stringify([localStorage, sessionStorage, window.history.state])).not.toContain(
      'Zo',
    );

    // After another screen it begins again.
    await follow('Zoë b');
    await follow('Back to Home');
    await follow('All requests');
    expect(rows()).toHaveLength(2);
    expect(document.activeElement?.textContent).toBe('All requests');

    // And for whoever signs in next.
    await press('Show more Requests');
    await follow('Zoë b');
    answers['GET session'] = as('STAFF', 'lee@clinic.example');
    await pass(3000);
    await follow('All requests');
    await pass(0);
    expect(rows()).toHaveLength(2);
  });

  it('say every time as it is where the practice is', async () => {
    answers['GET session'] = () =>
      Response.json({
        ...{ role: 'PRACTICE_ADMIN', state: 'SIGNED_IN', practice: PRACTICE, email: EMAIL },
        ...{ ...MODE, endsInSeconds: 28_800, warnInSeconds: 28_200, timeZone: 'Australia/Perth' },
      });
    answers[OPEN] = one({ status: 'COMPLETE', since: '2026-12-20T15:30:00Z' });
    answers[VIEWED] = () =>
      Response.json({
        openings: [{ id: 'x', name: null, at: '2026-12-23T16:05:00Z' }],
        more: false,
      });
    await open('/requests/one');
    await press('Show who opened this Request');
    const said = text().replace(/\s/g, ' ');
    // In Sydney it was the next day already.
    expect(said).toContain('23 December 2026, 9:30 pm, Kim Invented');
    expect(said).toContain('20 December 2026');
    expect(said).toContain(
      "somebody in your practice whose name isn't known, 24 December 2026, 12:05 am",
    );
  });
});

describe('the passkeys of the Super Admin', () => {
  const ID = '0190c1a0-0000-7000-8000-00000000000a';
  const OTHER = '0190c1a0-0000-7000-8000-00000000000b';
  const AT = '2026-12-24T01:00:00Z';
  const passkey = (id: string, name: string, used: boolean, more = {}) => ({
    ...{ id, name, canBeCopied: false, addedAt: AT, ofThisSession: false },
    ...(used && { lastUsedAt: AT }),
    ...more,
  });
  const all =
    (complete: boolean, ...passkeys: object[]) =>
    () =>
      Response.json({ complete, passkeys });
  const question = () =>
    Response.json({ challenge: '-_8', address: 'app.localhost', allowed: ['AQI'], seconds: 300 });
  const newQuestion = () =>
    Response.json({
      ...{ challenge: '-_8', address: 'app.localhost', owner: 'AQ', email: 'robin@clinic.example' },
      ...{ algorithms: [-7, -257], present: ['AQI'], seconds: 300 },
    });
  const bytes = (...values: number[]) => new Uint8Array(values).buffer;
  const create = vi.fn<(options: CredentialCreationOptions) => Promise<Credential | null>>();
  const get = vi.fn<(options: CredentialRequestOptions) => Promise<Credential | null>>();
  class FakeCredential {
    rawId = bytes(1, 2);
    constructor(readonly response: object) {}
  }
  const made = () =>
    Promise.resolve(
      new FakeCredential({
        ...{ clientDataJSON: bytes(251, 255), attestationObject: bytes(1) },
      }) as unknown as Credential,
    );
  const used = () =>
    Promise.resolve(
      new FakeCredential({
        ...{ clientDataJSON: bytes(251, 255), authenticatorData: bytes(1) },
        ...{ signature: bytes(2), userHandle: bytes(3) },
      }) as unknown as Credential,
    );
  const USE = {
    ...{ credential: 'AQI', clientData: '-_8', authenticatorData: 'AQ', signature: 'Ag' },
    userHandle: 'Aw',
  };
  const bodyOf = (what: string) => asked.filter((one) => one.what === what).at(-1)?.body;
  const text = () => document.body.textContent;

  beforeEach(() => {
    answers['GET session'] = signedIn;
    create.mockReset().mockImplementation(made);
    get.mockReset().mockImplementation(used);
    vi.stubGlobal('PublicKeyCredential', FakeCredential);
    Object.defineProperty(navigator, 'credentials', { value: { create, get }, configurable: true });
  });
  afterEach(() => {
    Reflect.deleteProperty(navigator, 'credentials');
    Reflect.deleteProperty(globalThis, 'PublicKeyCredential');
  });

  async function typeProof() {
    type('Password', 'invented horse battery');
    type('6-digit code', '123 456');
    await press('Continue');
  }

  it('are added with the password and a code, and count after their first use', async () => {
    await open('/security');
    expect(screen.getByRole('button', { name: 'Change my password' })).toBeTruthy();
    await press('Add a passkey');
    expect(heading()).toBe('Add a passkey');
    await press('Continue');
    expect(text()).toContain('Give the device a name.');
    type('Name of the device', 'ä'.repeat(61));
    await press('Continue');
    expect(text()).toContain('This name is too long.');
    type('Name of the device', ' Laptop ');
    await press('Continue');
    expect(reason()).toContain('Fill in your password');
    expect(times('POST passkeys/new')).toBe(0);

    answers['POST passkeys/new'] = newQuestion;
    await typeProof();
    expect(bodyOf('POST passkeys/new')).toEqual({
      name: ' Laptop ',
      proof: { password: 'invented horse battery', code: '123456' },
    });
    expect(create).not.toHaveBeenCalled();
    answers['POST passkeys'] = () => Response.json({ id: ID });
    await press('Make the passkey');
    const { publicKey } = create.mock.calls[0]?.[0] ?? {};
    expect(publicKey).toMatchObject({
      challenge: new Uint8Array([251, 255]),
      rp: { id: 'app.localhost' },
      excludeCredentials: [{ id: new Uint8Array([1, 2]) }],
      authenticatorSelection: { residentKey: 'required', userVerification: 'required' },
      pubKeyCredParams: [
        { type: 'public-key', alg: -7 },
        { type: 'public-key', alg: -257 },
      ],
    });
    expect(bodyOf('POST passkeys')).toEqual({
      name: ' Laptop ',
      clientData: '-_8',
      attestation: 'AQ',
    });
    expect(heading()).toBe('Use your new passkey');
    expect(text()).not.toContain("can't be undone");

    answers[`POST passkeys/${ID}/first-use/question`] = question;
    answers[`POST passkeys/${ID}/first-use`] = nothing;
    answers['GET passkeys'] = all(false, passkey(ID, 'Laptop', true));
    const sessions = times('GET session');
    await press('Sign in with this passkey');
    // The new session ends at another time than the one before.
    expect(times('GET session')).toBe(sessions + 1);
    expect(get.mock.calls[0]?.[0].publicKey).toMatchObject({
      rpId: 'app.localhost',
      userVerification: 'required',
      allowCredentials: [{ id: new Uint8Array([1, 2]) }],
    });
    expect(bodyOf(`POST passkeys/${ID}/first-use`)).toEqual({ endsOldWay: false, ...USE });
    expect(heading()).toBe('Account security');
    expect(status()).toBe('The passkey works, and it counts from now on.');
    expect(screen.getByRole('button', { name: 'Change my password' })).toBeTruthy();
  });

  it('say before the last step that everything else ends, and then show nothing of it', async () => {
    const phone = passkey(OTHER, 'Phone', false, { canBeCopied: true });
    answers['GET passkeys'] = all(false, passkey(ID, 'Laptop', true), phone);
    await open('/security');
    expect(text()).toContain("can't be copied to another device");
    expect(text()).toContain('can be copied to other devices');
    expect(screen.queryByRole('button', { name: 'Add a passkey' })).toBeNull();
    await press('Use it once: Phone');
    expect(text()).toContain("it can't be undone");
    answers[`POST passkeys/${OTHER}/first-use/question`] = question;
    answers[`POST passkeys/${OTHER}/first-use`] = nothing;
    answers['GET passkeys'] = all(
      true,
      passkey(ID, 'Laptop', true),
      passkey(OTHER, 'Phone', true, { ofThisSession: true }),
    );
    await press('Sign in with this passkey');
    expect(bodyOf(`POST passkeys/${OTHER}/first-use`)).toEqual({ endsOldWay: true, ...USE });
    expect(status()).toContain('only your two passkeys let you in');
    expect(screen.queryByRole('button', { name: 'Change my password' })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();
    expect(text()).toContain('You are signed in with this one now.');
  });

  it('are removed after the question, with another passkey', async () => {
    const third = '0190c1a0-0000-7000-8000-00000000000c';
    answers['GET passkeys'] = all(
      true,
      passkey(ID, 'Laptop', true),
      passkey(OTHER, 'Phone', true),
      passkey(third, 'Key', true, { ofThisSession: true }),
    );
    await open('/security');
    await press('Remove: Key');
    expect(text()).toContain('you will be signed out here too');
    await press('Back to account security');
    await press('Remove: Laptop');
    expect(heading()).toBe('Remove a passkey');
    expect(screen.queryByLabelText('Password')).toBeNull();
    answers['POST passkeys/confirmation'] = question;
    answers[`POST passkeys/${ID}/remove`] = problem(403, 'sign-in-refused');
    await press('Remove this passkey');
    expect(bodyOf('POST passkeys/confirmation')).toEqual({ passkey: ID });
    expect(bodyOf(`POST passkeys/${ID}/remove`)).toEqual({ use: USE });
    expect(reason()).toContain("couldn't be accepted");
    answers[`POST passkeys/${ID}/remove`] = nothing;
    await press('Remove this passkey');
    expect(status()).toContain('The passkey is removed');
  });

  it('that opened this session sign out with it', async () => {
    answers['GET passkeys'] = all(false, passkey(ID, 'Laptop', true, { ofThisSession: true }));
    await open('/security');
    await press('Remove: Laptop');
    await press('Remove this passkey');
    expect(reason()).toContain('Fill in your password');
    type('Password', 'invented horse battery');
    type('6-digit code', '123456');
    answers[`POST passkeys/${ID}/remove`] = nothing;
    answers['GET session'] = signedOut;
    await press('Remove this passkey');
    expect(heading()).toBe('Sign in');
  });

  it('say why the device made none', async () => {
    answers['POST passkeys/new'] = newQuestion;
    await open('/security');
    await press('Add a passkey');
    type('Name of the device', 'Laptop');
    await typeProof();
    for (const [name, words] of [
      ['NotAllowedError', 'No passkey was used or made'],
      ['InvalidStateError', 'already has a passkey'],
      ['NotSupportedError', "can't use passkeys"],
      ['SecurityError', "don't work at this web address"],
    ] as const) {
      create.mockRejectedValueOnce(new DOMException('invented', name));
      await press('Make the passkey');
      expect(reason()).toContain(words);
    }
    Reflect.deleteProperty(globalThis, 'PublicKeyCredential');
    await press('Make the passkey');
    expect(reason()).toContain("can't use passkeys");
    vi.stubGlobal('PublicKeyCredential', FakeCredential);
    answers['POST passkeys'] = problem(403, 'sign-in-refused');
    await press('Make the passkey');
    expect(reason()).toContain('That took too long');
    expect(valueOf('Name of the device')).toBe('Laptop');
    expect(valueOf('Password')).toBe('');
  });

  it('take another name without another password and code', async () => {
    answers['POST passkeys/new'] = newQuestion;
    await open('/security');
    await press('Add a passkey');
    type('Name of the device', 'Laptop');
    await typeProof();
    await press('Change the name');
    expect(screen.queryByLabelText('Password')).toBeNull();
    type('Name of the device', ' ');
    await press('Continue');
    expect(text()).toContain('Give the device a name.');
    type('Name of the device', 'Phone');
    await press('Continue');
    expect(times('POST passkeys/new')).toBe(1);
    answers['POST passkeys'] = () => Response.json({ id: ID });
    await press('Make the passkey');
    expect(bodyOf('POST passkeys')).toMatchObject({ name: 'Phone' });
  });

  it('ask for a name before a passkey in use', async () => {
    answers['GET passkeys'] = all(true, passkey(ID, 'Laptop', true), passkey(OTHER, 'Phone', true));
    await open('/security');
    await press('Add a passkey');
    await press('Continue');
    expect(text()).toContain('Give the device a name.');
    expect(times('POST passkeys/confirmation')).toBe(0);
    expect(get).not.toHaveBeenCalled();
  });

  it('show the new list when another tab went on, with the warning', async () => {
    const [laptop, phone] = [passkey(ID, 'Laptop', false), passkey(OTHER, 'Phone', false)];
    answers['GET passkeys'] = all(false, laptop, phone);
    await open('/security');
    await press('Use it once: Phone');
    expect(text()).not.toContain("can't be undone");
    answers[`POST passkeys/${OTHER}/first-use/question`] = question;
    answers[`POST passkeys/${OTHER}/first-use`] = problem(409, 'list-changed');
    answers['GET passkeys'] = all(false, passkey(ID, 'Laptop', true), phone);
    await press('Sign in with this passkey');
    expect(heading()).toBe('Account security');
    expect(status()).toContain('Your passkeys changed meanwhile');
    await press('Use it once: Phone');
    expect(text()).toContain("it can't be undone");
    await press('Back to account security');

    // The old way has ended elsewhere, so a passkey confirms what the password did.
    await press('Remove: Phone');
    type('Password', 'invented horse battery');
    type('6-digit code', '123456');
    answers[`POST passkeys/${OTHER}/remove`] = problem(409, 'list-changed');
    answers['GET passkeys'] = all(true, passkey(ID, 'Laptop', true), passkey(OTHER, 'Phone', true));
    await press('Remove this passkey');
    expect(status()).toContain('Your passkeys changed meanwhile');
    expect(screen.queryByRole('button', { name: 'Change my password' })).toBeNull();
    await press('Add a passkey');
    type('Name of the device', 'Key');
    answers['POST passkeys/confirmation'] = problem(409, 'list-changed');
    await press('Continue');
    expect(status()).toContain('Your passkeys changed meanwhile');
  });

  it('say that a device is of no use, or that another tab asked', async () => {
    answers['GET passkeys'] = all(false, passkey(ID, 'Old key', false));
    await open('/security');
    await press('Use it once: Old key');
    answers[`POST passkeys/${ID}/first-use/question`] = question;
    answers[`POST passkeys/${ID}/first-use`] = problem(409, 'passkey-unsuitable');
    await press('Sign in with this passkey');
    expect(reason()).toContain('take another device');
    answers[`POST passkeys/${ID}/first-use`] = problem(409, 'question-ended');
    await press('Sign in with this passkey');
    expect(reason()).toContain('another tab asked too');
  });

  it('may have taken the place of the password when the last answer was lost', async () => {
    answers['GET passkeys'] = all(
      false,
      passkey(ID, 'Laptop', true),
      passkey(OTHER, 'Phone', false),
    );
    await open('/security');
    await press('Use it once: Phone');
    answers[`POST passkeys/${OTHER}/first-use/question`] = question;
    answers[`POST passkeys/${OTHER}/first-use`] = unreachable;
    await press('Sign in with this passkey');
    expect(reason()).toContain('There is a problem');
    answers[`POST passkeys/${OTHER}/first-use/question`] = signedOut;
    answers['GET session'] = signedOut;
    await press('Sign in with this passkey');
    expect(heading()).toBe('Sign in');
    expect(status()).toContain('Then only your two passkeys let you in');
    answers['POST session/passkey/question'] = question;
    answers['POST session/passkey'] = nothing;
    answers['GET session'] = signedIn;
    await press('Sign in with a passkey');
    expect(heading()).toBe('Account security');
    answers['GET session'] = signedOut;
    answers['GET passkeys'] = signedOut;
    await pass(3000);
    expect(heading()).toBe('Sign in');
    expect(status()).not.toContain('only your two passkeys');
  });

  it('look again when no answer came, because it may have worked', async () => {
    answers['POST passkeys/new'] = newQuestion;
    await open('/security');
    await press('Add a passkey');
    type('Name of the device', 'Laptop');
    await typeProof();
    answers['POST passkeys'] = unreachable;
    answers['GET passkeys'] = all(false, passkey(ID, 'Laptop', false));
    await press('Make the passkey');
    expect(status()).toContain('This is how it is now');
    expect(text()).toContain("Not used yet, so it doesn't count");
    await press('Use it once: Laptop');
    answers[`POST passkeys/${ID}/first-use/question`] = problem(404, 'not-found');
    await press('Sign in with this passkey');
    expect(heading()).toBe('Account security');
  });

  it('say when the server gives no list, and ask again', async () => {
    answers['GET passkeys'] = unreachable;
    await open('/security');
    expect(reason()).toContain("can't be shown");
    expect(screen.queryByRole('button', { name: 'Change my password' })).toBeNull();
    answers['GET passkeys'] = all(false);
    await press('Try again');
    expect(screen.getByRole('button', { name: 'Add a passkey' })).toBeTruthy();
    cleanup();
    answers['GET passkeys'] = signedOut;
    answers['GET session'] = signedIn;
    await open('/');
    fireEvent.click(screen.getByRole('link', { name: 'Account security' }));
    answers['GET session'] = signedOut;
    await pass(0);
    expect(heading()).toBe('Sign in');
  });

  it('are never asked for by anybody else', async () => {
    answers['GET session'] = () =>
      Response.json({
        ...{ role: 'STAFF', state: 'SIGNED_IN', practice: ID, email: 'lee@clinic.example' },
        ...MODE,
        ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
      });
    await open('/security');
    expect(screen.getByRole('button', { name: 'Change my password' })).toBeTruthy();
    expect(times('GET passkeys')).toBe(0);
    expect(text()).not.toContain('passkey');
  });

  it('sign in without an email address', async () => {
    answers['GET session'] = signedOut;
    await open('/');
    answers['POST session/passkey/question'] = question;
    answers['POST session/passkey'] = problem(403, 'sign-in-refused');
    await press('Sign in with a passkey');
    expect(reason()).toContain("couldn't be accepted");
    get.mockRejectedValueOnce(new DOMException('invented', 'NotAllowedError'));
    await press('Sign in with a passkey');
    expect(reason()).toContain('No passkey was used or made');
    answers['POST session/passkey/question'] = problem(429, 'too-many-tries');
    await press('Sign in with a passkey');
    expect(reason()).toContain('too many wrong tries');
    answers['POST session/passkey/question'] = unreachable;
    await press('Sign in with a passkey');
    expect(reason()).toContain('There is a problem');
    await press('Sign in');
    expect(reason()).toContain('Fill in your email address');

    answers['POST session/passkey/question'] = question;
    answers['POST session/passkey'] = nothing;
    answers['GET session'] = signedIn;
    await press('Sign in with a passkey');
    expect(bodyOf('POST session/passkey')).toEqual(USE);
    expect(heading()).toBe('Home');
  });

  describe('with a link of the private command', () => {
    const link = () => Response.json({ email: 'robin@clinic.example' });

    async function make(name: string, id: string) {
      type('Name of the device', name);
      answers['POST set-up/passkeys/new'] = newQuestion;
      answers['POST set-up/passkeys'] = () => Response.json({ id });
      await press('Continue');
      await press('Make the passkey');
    }
    async function useIt(finished: boolean) {
      answers['POST set-up/passkeys/first-use/question'] = question;
      answers['POST set-up/passkeys/first-use'] = () => Response.json({ finished });
      await press('Sign in with this passkey');
    }

    beforeEach(() => {
      answers['GET session'] = signedOut;
      answers['POST set-up/open'] = link;
    });

    it('are two, one after the other, and never a password', async () => {
      await open('/set-up#invented-link');
      expect(screen.getByRole('heading', { name: 'Passkey 1 of 2' })).toBeTruthy();
      expect(screen.queryByLabelText('New password')).toBeNull();
      await make('Laptop', ID);
      await useIt(false);
      expect(bodyOf('POST set-up/passkeys/first-use')).toEqual({
        ...{ passkey: ID, endsOldWay: false },
        ...USE,
      });
      expect(screen.getByRole('heading', { name: 'Passkey 2 of 2' })).toBeTruthy();
      await make('Phone', OTHER);
      answers['GET session'] = signedIn;
      await useIt(true);
      expect(bodyOf('POST set-up/passkeys/first-use')).toMatchObject({ endsOldWay: true });
      expect(heading()).toBe('Home');
    });

    it('start again when it is not known how far it went', async () => {
      await open('/set-up#invented-link');
      type('Name of the device', 'Laptop');
      answers['POST set-up/passkeys/new'] = newQuestion;
      answers['POST set-up/passkeys'] = unreachable;
      await press('Continue');
      await press('Make the passkey');
      expect(status()).toContain('Start from the beginning');
      await press('Start from the beginning');
      expect(times('POST set-up/open')).toBe(2);
      expect(screen.getByRole('heading', { name: 'Passkey 1 of 2' })).toBeTruthy();
    });

    it('start again when the device is of no use', async () => {
      await open('/set-up#invented-link');
      await make('Old key', ID);
      expect(screen.queryByRole('button', { name: 'Start from the beginning' })).toBeNull();
      answers['POST set-up/passkeys/first-use/question'] = question;
      answers['POST set-up/passkeys/first-use'] = problem(409, 'passkey-unsuitable');
      await press('Sign in with this passkey');
      await press('Start from the beginning');
      await press('Start from the beginning');
      expect(times('POST set-up/open')).toBe(2);
      expect(screen.getByRole('heading', { name: 'Passkey 1 of 2' })).toBeTruthy();
    });

    it('may be ready when the last answer was lost', async () => {
      await open('/set-up#invented-link');
      await make('Laptop', ID);
      await useIt(false);
      await make('Phone', OTHER);
      answers['POST set-up/passkeys/first-use/question'] = question;
      answers['POST set-up/passkeys/first-use'] = unreachable;
      await press('Sign in with this passkey');
      expect(reason()).toContain('There is a problem');
      answers['POST set-up/passkeys/first-use/question'] = problem(403, 'link-refused');
      await press('Sign in with this passkey');
      expect(heading()).toBe('Your account may be ready');
      expect(text()).toContain('one of your new passkeys');
      expect(text()).toContain('--reset');
    });

    it('end when the link is too old', async () => {
      await open('/set-up#invented-link');
      type('Name of the device', 'Laptop');
      answers['POST set-up/passkeys/new'] = problem(403, 'link-refused');
      await press('Continue');
      expect(status()).toMatch(/^This link can't be used/);
    });

    it('are for nobody who was invited', async () => {
      await open('/join#invented-link');
      expect(status()).toContain('There is a problem');
    });
  });
});
