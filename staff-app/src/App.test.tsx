import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { QrCode } from './features/set-up/QrCode';
import './i18n';
import { PRIMEREACT } from './shared/primereact';

const nothing = () => new Response(null, { status: 204 });
const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
const running = () => Response.json({ status: 'running' });
const signedIn = () => Response.json({ role: 'SUPER_ADMIN' });
const signedOut = problem(401, 'not-signed-in');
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
const reason = () => screen.getByRole('alert').textContent;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const type = (label: string, text: string) => {
  fireEvent.change(screen.getByLabelText(label), { target: { value: text } });
};
const valueOf = (label: string) => screen.getByLabelText<HTMLInputElement>(label).value;
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function open(address: string) {
  window.history.replaceState(null, '', address);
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
  answers = { 'GET session': signedOut, 'GET status': running };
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
    });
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

  it('finishes the account, and leads to the sign-in page', async () => {
    await open('/set-up#invented-link');
    type('New password', 'an invented password');
    type('6-digit code', '123 456');
    answers['POST set-up/finish'] = nothing;
    await press('Finish');

    expect(heading()).toBe('Your account is ready');
    expect(asked.at(-1)?.body).toEqual({
      token: 'invented-link',
      password: 'an invented password',
      code: '123456',
    });
    await press('Go to sign in');
    expect(heading()).toBe('Sign in');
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
