import { OUR_COLOUR } from '@filesacross/ui-tokens/practiceColour';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../../App';
import '../../i18n';
import { pageAddressIn } from './address';
// Loaded before the clock stands still. The app loads it only for its own addresses.
import './PublicPage';

const PAGE = '0190c1a0-0000-7000-8000-0000000000a1';
const SAYS = {
  ...{ page: PAGE, name: 'Red Gum Clinic', phone: '(02) 5550 1234', colour: OUR_COLOUR },
  ...{ visit: '0190c1a0-0000-7000-8000-0000000000b1', mostOldPractices: 10, codesPerHour: 3 },
  ...{ secondsLeft: 600, secondsUntilWarning: 540, canStay: true },
};
const OPEN = 'POST public-pages/open';
const STAY = `POST public-pages/${PAGE}/continue`;
const NONE = () =>
  Response.json({ type: 'about:blank', status: 404, code: 'page-not-available' }, { status: 404 });
const shown =
  (more: object = {}) =>
  () =>
    Response.json({ ...SAYS, ...more });
const unreachable = () => Promise.reject(new TypeError('failed'));
const MINUTE = 60_000;

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const times = (what: string) => asked.filter((one) => one.what === what).length;
const text = () => document.body.textContent;
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function open(address: string) {
  window.history.replaceState(null, '', address);
  render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
  await pass(0);
}
/** Somebody does something with the page. */
async function use() {
  fireEvent.pointerDown(document.body);
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  // Not known to this imitation of a browser.
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true;
  };
  HTMLDialogElement.prototype.close = function () {
    this.open = false;
  };
  asked = [];
  answers = { [OPEN]: shown(), [STAY]: shown() };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/visitor\//, '')}`;
    const body = await request.text();
    asked.push({ what, body: body ? JSON.parse(body) : undefined });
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

describe('the public page of a practice', () => {
  /** SHOWN. */
  it('shows who it belongs to and how it goes, and keeps nothing in the browser', async () => {
    await open('/p/red-gum-clinic');
    expect(asked).toEqual([{ what: OPEN, body: { address: 'red-gum-clinic' } }]);
    expect(heading()).toBe('Red Gum Clinic');
    // It is in the history of the browser, where others can read it.
    expect(document.title).not.toContain('Red Gum Clinic');
    expect(screen.getAllByRole('listitem').map((one) => one.textContent)).toEqual([
      'Say who you are, and which practice you went to before.',
      'Read the form, and sign it on your screen.',
      'Your old practice is then asked to send your records to Red Gum Clinic.',
    ]);
    expect(screen.getByRole('link', { name: 'Phone (02) 5550 1234' }).getAttribute('href')).toBe(
      'tel:0255501234',
    );
    expect([localStorage.length, sessionStorage.length]).toEqual([0, 0]);
    expect(window.location.pathname).toBe('/p/red-gum-clinic');
  });

  it('uses only readable shades of the colour', async () => {
    await open('/p/red-gum-clinic');
    const style = screen.getByRole('main').parentElement?.style;
    expect(style?.getPropertyValue('--act')).toMatch(/^light-dark\(/);
  });

  /** NOT_AVAILABLE. */
  it('never says why it is not available', async () => {
    answers[OPEN] = NONE;
    await open('/p/red-gum-clinic');
    expect(heading()).toBe("This page isn't available");
    expect(text()).toContain('Please phone the practice.');
    expect(text()).not.toMatch(/Red Gum|\d/);
    // Nothing is asked again by itself.
    await pass(20 * MINUTE);
    await use();
    expect(asked).toHaveLength(1);
  });

  it('looks again when somebody comes back to the window, at most every 5 seconds', async () => {
    answers[OPEN] = NONE;
    await open('/p/red-gum-clinic');
    const look = async () => {
      fireEvent(window, new Event('focus'));
      await pass(0);
    };
    await look();
    await pass(4_900);
    await look();
    expect(asked).toHaveLength(1);
    await pass(200);
    await look();
    await look();
    expect(times(OPEN)).toBe(2);
    expect(heading()).toBe("This page isn't available");
    answers[OPEN] = shown();
    await pass(5_000);
    await look();
    expect(heading()).toBe('Red Gum Clinic');
  });

  it('can be tried again when nothing answers', async () => {
    answers[OPEN] = unreachable;
    await open('/p/red-gum-clinic');
    expect(heading()).toBe('Opening the page');
    answers[OPEN] = shown();
    await press('Try again');
    expect(heading()).toBe('Red Gum Clinic');
  });

  it('asks for more time while somebody is there, at most once a minute', async () => {
    await open('/p/red-gum-clinic');
    await use();
    await pass(MINUTE - 1000);
    await use();
    expect(times(STAY)).toBe(0);
    await pass(1000);
    await use();
    await use();
    expect(times(STAY)).toBe(1);
    // Ten minutes from then on.
    await pass(9 * MINUTE - 1000);
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(2000);
    expect(screen.queryByRole('dialog')).not.toBeNull();
  });

  /** IDLE. */
  it('warns, and goes on when somebody says so', async () => {
    await open('/p/red-gum-clinic');
    await pass(9 * MINUTE);
    expect(screen.getByRole('dialog').textContent).toContain('Are you still there?');
    expect(screen.getByRole('dialog').textContent).toContain('in less than 1 minute.');
    answers[STAY] = unreachable;
    await press("Yes, I'm still here");
    expect(text()).toContain("The system doesn't answer");
    answers[STAY] = shown();
    await press("Yes, I'm still here");
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(heading()).toBe('Red Gum Clinic');
  });

  /** However much somebody does, and it is the same for the next visit. */
  it('says when its longest time is nearly over, and then begins again', async () => {
    await open('/p/red-gum-clinic');
    await pass(MINUTE);
    const last = { secondsLeft: 180, secondsUntilWarning: 120, canStay: false };
    answers[STAY] = shown(last);
    await use();
    await pass(2 * MINUTE - 1000);
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(1000);
    expect(screen.getByRole('dialog').textContent).toContain('This page will start again soon');
    expect(screen.getByRole('dialog').textContent).toContain('in less than 1 minute.');
    await press('Go on');
    expect(screen.queryByRole('dialog')).toBeNull();
    // Nothing that somebody does makes it longer, and it isn't said twice.
    answers[STAY] = shown({ ...last, secondsLeft: 30, secondsUntilWarning: 0 });
    await pass(30_000);
    await use();
    await pass(29_000);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(times(OPEN)).toBe(1);
    await pass(2000);
    await use();
    expect(times(OPEN)).toBe(2);
    expect(heading()).toBe('Red Gum Clinic');
    // The next visit has its own.
    await pass(MINUTE);
    answers[STAY] = shown({ ...last, secondsUntilWarning: 0 });
    await use();
    await pass(1000);
    expect(screen.queryByRole('dialog')).not.toBeNull();
  });

  /** IDLE. Nothing there is secret, so the next person finds the page and not an empty place. */
  it('begins again for whoever uses it after its time', async () => {
    await open('/p/red-gum-clinic');
    await pass(10 * MINUTE + 1000);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(heading()).toBe('Red Gum Clinic');
    await pass(60 * MINUTE);
    expect(asked).toHaveLength(1);
    await use();
    expect([times(OPEN), times(STAY)]).toEqual([2, 0]);
    expect(heading()).toBe('Red Gum Clinic');
  });

  it('opens again when its visit is gone and the page is still there', async () => {
    await open('/p/red-gum-clinic');
    await pass(MINUTE);
    answers[STAY] = NONE;
    answers[OPEN] = shown({ name: 'Red Gum Medical' });
    await use();
    expect(heading()).toBe('Red Gum Medical');
  });

  /** OFF_MEANWHILE. */
  it('is gone once the practice switched it off', async () => {
    await open('/p/red-gum-clinic');
    await pass(MINUTE);
    answers[STAY] = NONE;
    answers[OPEN] = NONE;
    fireEvent(window, new Event('focus'));
    await pass(0);
    expect(heading()).toBe("This page isn't available");
    expect(text()).not.toContain('Red Gum');
  });

  it('asks nothing of the server at the other addresses of the app', async () => {
    answers['GET status'] = () => Response.json({ status: 'running' });
    await open('/');
    expect(times(OPEN)).toBe(0);
    expect(heading()).not.toBe('Opening the page');
  });
});

it.each([
  ['/p/red-gum', 'red-gum'],
  ['/p/Red-Gum/', 'Red-Gum'],
  ['/p/', ''],
  ['/p/a/b', 'a/b'],
  ['/p/%20', '%20'],
  ['/p', ''],
  ['/P', ''],
  ['/P/HIGH-STREET', 'HIGH-STREET'],
  ['/P/HIGH-STREET/', 'HIGH-STREET'],
  ['/pages', undefined],
  ['/', undefined],
  ['/privacy', undefined],
])('finds the address of a page in %s', (pathname, address) => {
  expect(pageAddressIn({ pathname })).toBe(address);
});
