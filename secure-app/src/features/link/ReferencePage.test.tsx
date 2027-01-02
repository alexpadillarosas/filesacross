import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../../App';
import '../../i18n';

const LINK = '0190c1a0-0000-7000-8000-000000000001';
const TITLE = 'Received a request for records?';
const CODE_TITLE = "Check your practice's inbox";
const NO_REFERENCE =
  "This isn't a reference. It has 6 letters and numbers, such as 7KQ-4TX, and never a 0 or a 1. Please check the email subject.";

const problem = (status: number, code: string, more = {}) =>
  Response.json({ type: 'about:blank', status, code, ...more }, { status });
const opened = {
  ...{ link: LINK, state: 'WORKS', practice: { name: 'Red Gum Clinic', phone: '(02) 5550 1234' } },
  ...{ codesSent: 1, codeSent: false, codeOpen: false, rememberDays: 30 },
  visit: { secondsLeft: 3600, secondsUntilWarning: 3540 },
};
const asked = (more = {}) => Response.json({ rememberDays: 30, ...more });
const unreachable = () => Promise.reject(new TypeError('failed'));

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
type Answer = () => Response | Promise<Response>;
let answers: Record<string, Answer>;
let calls: { what: string; body: unknown }[];
const ASK = 'POST references/ask';
const ENTER = 'POST references/enter';
const RESUME = `POST links/${LINK}/resume`;

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const text = () => document.body.textContent;
const bodies = (what: string) => calls.filter((one) => one.what === what).map((one) => one.body);
const here = () => window.location.pathname + window.location.hash;
const box = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Reference' });
const field = () => screen.getByRole<HTMLInputElement>('textbox', { name: '6-digit code' });
const alerts = () =>
  screen
    .getAllByRole('alert')
    .map((one) => one.textContent)
    .filter((words) => words !== '');
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function visit(address: string) {
  window.history.replaceState(null, '', address);
  render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
  await pass(0);
}
/** Another address in the same window. */
async function paste(hash: string) {
  window.history.pushState(null, '', hash);
  fireEvent(window, new HashChangeEvent('hashchange'));
  await pass(0);
}
async function ask(reference: string) {
  fireEvent.change(box(), { target: { value: reference } });
  await press('Send me a code');
}
async function enter(code: string) {
  fireEvent.change(field(), { target: { value: code } });
  await press('Open the request');
}
/** The Back button brings the whole page back as it was. */
async function comeBack() {
  const event = new Event('pageshow');
  Object.defineProperty(event, 'persisted', { value: true });
  fireEvent(window, event);
  await pass(0);
}
/** An answer that comes when the test says so. */
function late() {
  let give: (answer: Response) => void = () => undefined;
  const answer = new Promise<Response>((resolve) => {
    give = resolve;
  });
  return { answer: () => answer, give };
}
/** Such as "11:00 am", with whatever space the browser puts there. */
const plain = (words: string | undefined) => words?.replace(/\s/g, ' ');

beforeEach(() => {
  vi.useFakeTimers({ now: new Date('2026-12-24T10:00:00') });
  calls = [];
  answers = {
    'GET status': () => Response.json({ status: 'running' }),
    'POST forms/leave': () => new Response(null, { status: 204 }),
    [ASK]: () => asked(),
    [ENTER]: () => Response.json(opened),
    [RESUME]: () => Response.json(opened),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.split('/api/visitor/')[1] ?? ''}`;
    const body = await request.text();
    if (what !== 'GET status') {
      calls.push({ what, body: body && (JSON.parse(body) as unknown) });
    }
    return (answers[what] ?? (() => problem(500, 'internal-error')))();
  });
});
afterEach(() => {
  cleanup();
  server.mockReset();
  vi.restoreAllMocks();
  vi.useRealTimers();
  window.localStorage.clear();
});

describe('the box for the reference', () => {
  it('stands at the address of this app, with the words about forms and the system', async () => {
    await visit('/');
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe('');
    expect(text()).toContain("scan the code on the practice's screen");
    expect(screen.getByRole('status').textContent).toBe('The system is running');
    await ask('7kq 4tx');
    expect(bodies(ASK)).toMatchObject([{ reference: '7KQ-4TX' }]);
    expect(heading()).toBe(CODE_TITLE);
    expect(text()).not.toContain('scan the code');
  });

  it.each(['', '7KQ', '0KQ-4TX', 'Red Gum'])(
    'says how one looks after "%s", and asks nobody',
    async (typed) => {
      await visit('/#reference=');
      for (const button of ['Send me a code', 'I already have a code']) {
        fireEvent.change(box(), { target: { value: typed } });
        await press(button);
        expect(alerts()).toEqual([NO_REFERENCE]);
        expect(box().getAttribute('aria-invalid')).toBe('true');
        expect(document.activeElement).toBe(box());
        expect(heading()).toBe(TITLE);
      }
      expect(calls).toEqual([]);
    },
  );

  it.each([
    ['/#reference=7KQ-4TX', '7KQ-4TX'],
    ['/upload#reference=%207kq%E2%80%934tx', ' 7kq\u20134tx'],
    ['/#reference=%3Cb%3Ehello', '<b>hello'],
    ['/#reference=%E0%A4%A', ''],
    [`/#reference=${'A'.repeat(500)}`, 'A'.repeat(100)],
  ])('is filled in from %s, which is gone at once, and nothing is sent', async (address, typed) => {
    const entries = window.history.length;
    await visit(address);
    expect(here()).toBe('/');
    expect(window.history.length).toBe(entries);
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe(typed);
    await pass(60_000);
    expect(calls).toEqual([]);
  });

  it('never keeps a reference in the browser', async () => {
    const kept = vi.spyOn(Storage.prototype, 'setItem');
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    await enter('123 456');
    expect(kept).not.toHaveBeenCalled();
    expect(document.cookie).not.toContain('7KQ');
    expect(window.location.href).not.toContain('7KQ');
  });
});

describe('asking for a code', () => {
  it('says only what is true for every reference', async () => {
    await visit('/#reference=7kq4tx');
    await press('Send me a code');
    expect(heading()).toBe(CODE_TITLE);
    expect(document.activeElement?.textContent).toBe(CODE_TITLE);
    expect(text()).toContain("If 7KQ-4TX is right, we've sent a 6-digit code.");
    expect(text()).toContain(
      'Nothing arrived? Check the reference, look in junk mail, or phone the practice that contacted you.',
    );
    expect(text()).not.toMatch(/Red Gum|5550/);
    await press('Send another code');
    expect(screen.getByRole('status').textContent).toBe(
      "If the reference is right, we've sent another code.",
    );
    const presses = bodies(ASK) as { press: string }[];
    expect(presses).toHaveLength(2);
    expect(presses[0]?.press).not.toBe(presses[1]?.press);
  });

  it('is the same press after a lost answer, but not for another reference or later', async () => {
    await visit('/');
    answers[ASK] = unreachable;
    await ask('7KQ-4TX');
    expect(alerts()).toEqual([
      "We couldn't reach the system, so we don't know whether that worked. Please try again.",
    ]);
    expect(heading()).toBe(TITLE);
    await ask('7kq4tx');
    await ask('222-222');
    await pass(6 * 60_000);
    await ask('222-222');
    const [one, same, other, later] = (bodies(ASK) as { press: string }[]).map((b) => b.press);
    expect(same).toBe(one);
    expect(other).not.toBe(one);
    expect(later).not.toBe(other);
  });

  it('gets another ID when the first one is refused, but only once', async () => {
    await visit('/');
    answers[ASK] = () => problem(400, 'bad-request');
    await ask('7KQ-4TX');
    expect(alerts()[0]).toMatch(/^We couldn't reach the system/);
    const presses = (bodies(ASK) as { press: string }[]).map((body) => body.press);
    expect(new Set(presses).size).toBe(2);
    expect(presses).toHaveLength(2);
    let times = 0;
    answers[ASK] = () => (++times === 1 ? problem(400, 'bad-request') : asked());
    await press('Send me a code');
    expect(heading()).toBe(CODE_TITLE);
    expect(bodies(ASK)).toHaveLength(4);
  });

  it.each([
    [
      problem(429, 'code-limit', { nextAt: '2026-12-24T11:00:00' }),
      "That's as many codes as you can ask for with this reference for now. You can ask for another one at 11:00 am. If you have a code already, it may still work.",
    ],
    [
      problem(429, 'too-many-tries', { nextAt: '2026-12-24T11:00:00' }),
      'Too many tries. You can try again at 11:00 am, or phone the practice that contacted you.',
    ],
    [
      problem(429, 'too-many-calls'),
      "Nothing was sent, because there's too much traffic from your network at the moment. Please try again in a minute.",
    ],
    [problem(422, 'not-a-reference'), NO_REFERENCE],
    [
      problem(503, 'temporarily-unavailable'),
      "We couldn't reach the system, so we don't know whether that worked. Please try again.",
    ],
  ])('says why it went no further (%#)', async (answer, words) => {
    await visit('/');
    answers[ASK] = () => answer;
    await ask('7KQ-4TX');
    expect(alerts().map(plain)).toEqual([words]);
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe('7KQ-4TX');
  });

  it('keeps the box for the code when another one cannot be asked for', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    fireEvent.change(field(), { target: { value: '123' } });
    answers[ASK] = () => problem(429, 'code-limit', { nextAt: '2026-12-24T11:00:00' });
    await press('Send another code');
    expect(alerts()[0]).toMatch(/^That's as many codes/);
    expect(field().value).toBe('123');
  });

  it('opens the request at once in a browser that is remembered', async () => {
    await visit('/#reference=7KQ-4TX');
    answers[ASK] = () => asked({ link: opened });
    await press('Send me a code');
    expect(here()).toBe(`/upload#open=${LINK}`);
    expect(bodies(RESUME)).toEqual([{ reopen: true }]);
    expect(bodies(ENTER)).toEqual([]);
  });

  it('is pressed once, however fast somebody is', async () => {
    const slow = late();
    await visit('/#reference=7KQ-4TX');
    answers[ASK] = slow.answer;
    await press('Send me a code');
    await press('Please wait');
    await press('I already have a code');
    expect(bodies(ASK)).toHaveLength(1);
    expect(box().readOnly).toBe(true);
    slow.give(asked());
    await pass(0);
    expect(heading()).toBe(CODE_TITLE);
  });

  it('needs cookies', async () => {
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(false);
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    expect(heading()).toBe('This browser blocks cookies');
    expect(text()).toContain('Please allow cookies for this page, and then try again.');
    expect(calls).toEqual([]);
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(true);
    await press('Try again');
    expect(box().value).toBe('7KQ-4TX');
    await press('Send me a code');
    expect(heading()).toBe(CODE_TITLE);
  });
});

describe('the code', () => {
  it('opens the page of the request, as its link does', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    fireEvent.click(screen.getByRole('checkbox'));
    await enter(' 123 456 ');
    expect(bodies(ENTER)).toEqual([{ reference: '7KQ-4TX', code: ' 123 456 ', remember: true }]);
    expect(here()).toBe(`/upload#open=${LINK}`);
    expect(bodies(RESUME)).toEqual([{ reopen: true }]);
    expect(heading()).not.toBe(CODE_TITLE);
  });

  it('can be typed without asking for one, and nothing says that one was sent', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('I already have a code');
    expect(heading()).toBe(CODE_TITLE);
    expect(text()).toContain('Type the 6-digit code from the newest email about 7KQ-4TX.');
    expect(text()).not.toContain("we've sent");
    expect(screen.queryByRole('checkbox')).toBeNull();
    await press('Send me a code');
    expect(text()).toContain("If 7KQ-4TX is right, we've sent a 6-digit code.");
    expect(screen.getByRole('status').textContent).toBe('');
    expect(screen.getByRole('checkbox')).toBeTruthy();
  });

  it.each([
    [
      problem(422, 'wrong-code', { triesLeft: 4 }),
      "That code isn't right, or doesn't work any more. Check the reference and the newest email. 4 tries left.",
      'true',
    ],
    [
      problem(422, 'wrong-code', { triesLeft: 1 }),
      "That code isn't right, or doesn't work any more. Check the reference and the newest email. 1 try left.",
      'true',
    ],
    [problem(422, 'not-a-code'), 'The code has 6 digits.', 'true'],
    [
      problem(429, 'too-many-tries', { nextAt: '2026-12-24T11:00:00' }),
      'Too many tries. You can try again at 11:00 am, or phone the practice that contacted you.',
      'true',
    ],
    [problem(429, 'too-many-calls'), "We couldn't check it. Please try again.", 'false'],
    [problem(503, 'database-unavailable'), "We couldn't check it. Please try again.", 'false'],
  ])('says why it opened nothing (%#)', async (answer, words, isInvalid) => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    answers[ENTER] = () => answer;
    await enter('000000');
    expect(alerts().map(plain)).toEqual([words]);
    expect(document.activeElement).toBe(field());
    expect(field().getAttribute('aria-invalid')).toBe(isInvalid);
    expect(here()).toBe('/');
    // Ticking the box afterwards keeps the keyboard there.
    screen.getByRole('checkbox').focus();
    fireEvent.click(screen.getByRole('checkbox'));
    expect(document.activeElement).toBe(screen.getByRole('checkbox'));
  });

  it('is tried once more with the cookie that came with the first answer', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    let times = 0;
    answers[ENTER] = () => (++times === 1 ? problem(422, 'cookies-needed') : Response.json(opened));
    await enter('123456');
    expect(here()).toBe(`/upload#open=${LINK}`);
    expect(bodies(ENTER)).toHaveLength(2);
  });

  it('says when the browser keeps no cookies, and goes on there', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    answers[ENTER] = () => problem(422, 'cookies-needed');
    await enter('123456');
    expect(heading()).toBe('This browser blocks cookies');
    expect(bodies(ENTER)).toHaveLength(2);
    await press('Try again');
    expect(heading()).toBe(CODE_TITLE);
    expect(text()).toContain('If 7KQ-4TX is right');
    answers[ENTER] = () => Response.json(opened);
    await enter('123456');
    expect(here()).toBe(`/upload#open=${LINK}`);
    expect(bodies(ASK)).toHaveLength(1);
  });

  it('gives the reference back when it was the wrong one', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    await press('Change the reference');
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe('7KQ-4TX');
    await ask('222-222');
    expect(text()).toContain('If 222-222 is right');
  });
});

describe('the Back button', () => {
  it('brings back an empty box', async () => {
    await visit('/');
    await ask('0KQ-4TX');
    expect(alerts()).toEqual([NO_REFERENCE]);
    await comeBack();
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe('');
    expect(screen.getAllByRole('alert').every((one) => one.textContent === '')).toBe(true);
  });

  it('brings back an empty box from the page for the code', async () => {
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    fireEvent.change(field(), { target: { value: '123456' } });
    await comeBack();
    expect(heading()).toBe(TITLE);
    expect(box().value).toBe('');
    await ask('222-222');
    expect(field().value).toBe('');
    expect(text()).not.toContain('7KQ');
  });

  it.each(['Send me a code', 'Open the request'])(
    'drops the answer after "%s" that is still on its way',
    async (button) => {
      const slow = late();
      await visit('/#reference=7KQ-4TX');
      const isCode = button === 'Open the request';
      if (isCode) {
        await press('Send me a code');
      }
      answers[isCode ? ENTER : ASK] = slow.answer;
      await press(button);
      await comeBack();
      slow.give(isCode ? Response.json(opened) : asked());
      await pass(0);
      expect(heading()).toBe(TITLE);
      expect(here()).toBe('/');
      expect(text()).not.toContain('7KQ');
      // It is a new beginning, so nothing waits.
      answers[ASK] = () => asked();
      await ask('222-222');
      expect(heading()).toBe(CODE_TITLE);
    },
  );

  it('changes nothing when the page was loaded anew', async () => {
    await visit('/#reference=7KQ-4TX');
    fireEvent(window, new Event('pageshow'));
    await pass(0);
    expect(box().value).toBe('7KQ-4TX');
  });
});

describe('another address in the same window', () => {
  it('with a reference begins again, and drops what is still on its way', async () => {
    const slow = late();
    await visit('/#reference=7KQ-4TX');
    await press('Send me a code');
    answers[ENTER] = slow.answer;
    await enter('123456');
    await paste('#reference=222-222');
    expect(here()).toBe('/');
    expect(box().value).toBe('222-222');
    slow.give(Response.json(opened));
    await pass(0);
    expect(heading()).toBe(TITLE);
    expect(here()).toBe('/');
    expect(bodies(RESUME)).toEqual([]);
  });

  it.each([
    ['#form=invented-code', 'POST forms/open', "This code doesn't work"],
    ['/upload#invented-token', 'POST links/open', "This link doesn't work"],
    [`/upload#open=${LINK}`, RESUME, 'Please open the link again'],
  ])('with %s takes its place, from both of its pages', async (address, what, title) => {
    answers[what] = () => problem(403, 'link-refused');
    for (const isTyping of [false, true]) {
      await visit('/#reference=7KQ-4TX');
      if (isTyping) {
        await press('Send me a code');
      }
      await paste(address);
      expect(heading()).toBe(title);
      expect(text()).not.toContain('7KQ');
      cleanup();
    }
  });

  it('with a reference takes the place of a form, and of the bare page', async () => {
    answers['POST forms/open'] = () => problem(403, 'link-refused');
    await visit('/#form=invented-code');
    expect(heading()).toBe("This code doesn't work");
    await paste('#reference=7KQ-4TX');
    expect(box().value).toBe('7KQ-4TX');
    cleanup();
    await visit('/');
    await paste('#reference=222-222');
    expect(box().value).toBe('222-222');
    expect(here()).toBe('/');
  });
});
