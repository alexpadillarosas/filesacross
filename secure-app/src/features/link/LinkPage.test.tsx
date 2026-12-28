import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../../App';
import '../../i18n';

const ONE = '0190c1a0-0000-7000-8000-000000000001';
const TWO = '0190c1a0-0000-7000-8000-000000000002';
const TOKEN = 'invented-token_1';
const OTHER = 'invented-token_2';
const RED_GUM = { name: 'Red Gum Clinic', phone: '(02) 5550 1234' };
const HILL = { name: 'Hill Rooms', phone: '(03) 5550 9999' };
const HOUR = { secondsLeft: 3600, secondsUntilWarning: 3540 };

const problem = (status: number, code: string, more = {}) =>
  Response.json({ type: 'about:blank', status, code, ...more }, { status });
const shown = (more = {}) =>
  Response.json({
    ...{ link: ONE, state: 'WORKS', practice: RED_GUM, codesSent: 0, codeSent: false },
    ...{ codeOpen: false, rememberDays: 30, visit: null },
    ...more,
  });
const open = (more = {}) => shown({ visit: HOUR, codesSent: 1, ...more });
const sent = (more = {}) => shown({ codesSent: 1, codeSent: true, codeOpen: true, ...more });
const tooMany = (wait = 45) =>
  Response.json(
    { type: 'about:blank', status: 429, code: 'too-many-calls' },
    { status: 429, headers: { 'Retry-After': String(wait) } },
  );
const unreachable = () => Promise.reject(new TypeError('failed'));

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
type Answer = () => Response | Promise<Response>;
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];
const OPEN = 'POST links/open';
const RESUME = `POST links/${ONE}/resume`;
const CODE = `POST links/${ONE}/code`;
const ENTER = `POST links/${ONE}/enter`;
const LOOK = `GET links/${ONE}`;
const STAY = `POST links/${ONE}/active`;
const LEAVE = `POST links/${ONE}/leave`;

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const text = () => document.body.textContent;
const bodies = (what: string) => asked.filter((one) => one.what === what).map((one) => one.body);
const here = () => window.location.pathname + window.location.hash;
const field = () => screen.getByRole<HTMLInputElement>('textbox', { name: '6-digit code' });
const box = () => screen.getByRole('checkbox', { name: 'Remember this computer for this request' });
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
/** The Back button brings the whole page back as it was. */
async function comeBack() {
  const event = new Event('pageshow');
  Object.defineProperty(event, 'persisted', { value: true });
  fireEvent(window, event);
  await pass(0);
}
async function type(code: string) {
  fireEvent.change(field(), { target: { value: code } });
  await press('Open the request');
}
/** Up to the box for the code. */
async function askForCode() {
  await visit(`/upload#${TOKEN}`);
  answers[CODE] = () => sent();
  await press('Send me a code');
}
/** An answer that comes when the test says so. */
function late() {
  let give: (answer: Response) => void = () => undefined;
  const answer = new Promise<Response>((resolve) => {
    give = resolve;
  });
  return { answer: () => answer, give };
}

beforeEach(() => {
  vi.useFakeTimers();
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true;
    this.querySelector('button')?.focus();
  };
  HTMLDialogElement.prototype.close = function () {
    this.open = false;
  };
  asked = [];
  answers = {
    'GET status': () => Response.json({ status: 'running' }),
    [OPEN]: () => shown(),
    [ENTER]: () => open(),
    [LOOK]: () => Response.json(HOUR),
    [STAY]: () => Response.json(HOUR),
    [LEAVE]: () => new Response(null, { status: 204 }),
  };
  server.mockImplementation(async (request) => {
    // The token never stands in an address.
    expect(request.url).not.toContain('invented');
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
  vi.restoreAllMocks();
  vi.useRealTimers();
});

describe('a link', () => {
  it('leaves the address before anything is asked, and shows who asks', async () => {
    let before = '';
    answers[OPEN] = () => {
      before = here();
      return shown();
    };
    const entries = window.history.length;
    await visit(`/upload#${TOKEN}`);
    expect(before).toBe('/upload');
    expect(here()).toBe(`/upload#open=${ONE}`);
    expect(window.history.length).toBe(entries);
    // No code was asked for, and no form was closed.
    expect(asked).toEqual([{ what: OPEN, body: { token: TOKEN, reopen: true } }]);
    expect(heading()).toBe("Red Gum Clinic is asking for a patient's records");
    expect(text()).toContain('You can phone it on (02) 5550 1234.');
    expect(text()).toContain('FilesAcross has checked that Red Gum Clinic is a real practice.');
    expect(text()).not.toContain(TOKEN);
    expect(localStorage).toHaveLength(0);
    expect(sessionStorage).toHaveLength(0);
    expect(document.title).not.toContain('Red Gum');
  });

  it.each([
    ['LOCKED', RED_GUM, 'This link is locked', '(02) 5550 1234'],
    ['ENDED', RED_GUM, "This link doesn't work any more", '(02) 5550 1234'],
    ['ON_HOLD', RED_GUM, 'This request is on hold', '(02) 5550 1234'],
    ['ON_HOLD', null, 'This request is on hold', "It can't be used for now."],
  ])('that is %s says so and offers nothing', async (state, practice, title, words) => {
    answers[OPEN] = () => shown({ state, practice });
    await visit(`/upload#${TOKEN}`);
    expect(heading()).toBe(title);
    expect(text()).toContain(words);
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });

  it.each(['link-refused', 'bad-request'])('refused with %s says nothing else', async (code) => {
    answers[OPEN] = () => problem(403, code);
    await visit('/upload#anything');
    expect(heading()).toBe("This link doesn't work");
    expect(here()).toBe('/upload');
  });

  it('without a token asks nothing', async () => {
    await visit('/upload');
    expect(heading()).toBe("This link doesn't work");
    expect(asked).toEqual([]);
  });

  it('is asked again when the server was away', async () => {
    answers[OPEN] = unreachable;
    await visit(`/upload#${TOKEN}`);
    expect(screen.getByRole('status').textContent).toContain('There is a problem');
    answers[OPEN] = () => shown();
    await press('Try again');
    expect(heading()).toContain('Red Gum Clinic');
  });

  it('needs cookies', async () => {
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(false);
    await visit(`/upload#${TOKEN}`);
    expect(heading()).toBe('This browser blocks cookies');
    expect(asked).toEqual([]);
    expect(here()).toBe('/upload');
  });
});

describe('a page that is loaded again', () => {
  it('goes on where the link is open', async () => {
    answers[RESUME] = () => open();
    await visit(`/upload#open=${ONE}`);
    expect(heading()).toBe('The request is open');
    expect(here()).toBe(`/upload#open=${ONE}`);
  });

  it('needs the link where it is not', async () => {
    answers[RESUME] = () => problem(403, 'link-refused');
    await visit(`/upload#open=${ONE}`);
    expect(heading()).toBe('Please open the link again');
    // The same link, in the same window.
    await paste(`#${TOKEN}`);
    expect(heading()).toContain('is asking');
  });
});

describe('a code', () => {
  it('is sent when somebody presses, and typed as the email shows it', async () => {
    await askForCode();
    expect(bodies(CODE)).toEqual([{ token: TOKEN, codesSent: 0 }]);
    expect(heading()).toBe("Check your practice's inbox");
    expect(field().maxLength).toBe(-1);
    expect(box()).toHaveProperty('checked', false);
    expect(text()).toContain("Don't tick this on a shared computer.");
    await type(' 482 913 ');
    expect(bodies(ENTER)).toEqual([{ token: TOKEN, code: ' 482 913 ', remember: false }]);
    expect(heading()).toBe('The request is open');
    expect(text()).toContain('please phone Red Gum Clinic on (02) 5550 1234');
  });

  it('can be remembered, but not when that is switched off', async () => {
    await askForCode();
    fireEvent.click(box());
    await type('482913');
    expect(bodies(ENTER)).toEqual([{ token: TOKEN, code: '482913', remember: true }]);
    cleanup();
    answers[OPEN] = () => shown({ codeOpen: true, rememberDays: 0 });
    await visit(`/upload#${TOKEN}`);
    await press('I already have a code');
    expect(screen.queryByRole('checkbox')).toBeNull();
  });

  it('can be asked for again, and says when it can not', async () => {
    await askForCode();
    fireEvent.change(field(), { target: { value: '111' } });
    answers[CODE] = () => sent({ codesSent: 2 });
    await press('Send another code');
    expect(bodies(CODE)[1]).toEqual({ token: TOKEN, codesSent: 1 });
    expect(screen.getByRole('status').textContent).toContain("We've sent another code.");
    expect(field().value).toBe('111');
    const nextAt = new Date(2026, 11, 24, 14, 35).toISOString();
    answers[CODE] = () => problem(429, 'code-limit', { nextAt });
    await press('Send another code');
    expect(text()).toMatch(/You can ask for another one at 2:35\spm\./);
    // The keyboard stays where it was. Whoever has a code goes on.
    expect(document.activeElement).not.toBe(field());
    expect(field().getAttribute('aria-invalid')).toBe('false');
    await type('482913');
    expect(heading()).toBe('The request is open');
  });

  it('that somebody else asked for just before is not said to be another one', async () => {
    await askForCode();
    answers[CODE] = () => sent({ codeSent: false });
    await press('Send another code');
    expect(screen.getByRole('status').textContent).toContain(
      "We didn't send another code now, because one was sent just before.",
    );
    expect(text()).not.toContain("We've sent another code.");
  });

  it.each([
    [unreachable, "We don't know whether the code was sent."],
    [() => tooMany(), "Nothing was sent, because there's too much traffic from your network"],
  ])('that could not be sent again says so at that button', async (answer, words) => {
    await askForCode();
    answers[CODE] = answer;
    const button = screen.getByRole('button', { name: 'Send another code' });
    button.focus();
    await press('Send another code');
    expect(text()).toContain(words);
    // Nothing was typed, so nothing about that is wrong.
    expect(text()).not.toContain("We couldn't check it.");
    expect(document.activeElement).toBe(button);
  });

  it('says that nothing was sent when this address calls too often', async () => {
    await visit(`/upload#${TOKEN}`);
    answers[CODE] = () => tooMany();
    await press('Send me a code');
    expect(text()).toContain('Nothing was sent, because');
    expect(text()).not.toContain("We don't know whether");
  });

  it('that never left is not waited for', async () => {
    await askForCode();
    answers[OPEN] = () => shown({ codesSent: 1, codeOpen: true });
    await pass(30_000);
    expect(bodies(OPEN)[1]).toEqual({ token: TOKEN, reopen: false });
    fireEvent.change(field(), { target: { value: '482' } });
    await pass(30_000);
    expect(field().value).toBe('482');
    answers[OPEN] = () => shown({ codesSent: 1 });
    await pass(30_000);
    expect(heading()).toContain('is asking');
    expect(text()).toContain("The last code doesn't work any more, or its email couldn't be sent.");
    expect(screen.queryByRole('button', { name: 'I already have a code' })).toBeNull();
    const before = asked.length;
    await pass(120_000);
    expect(asked).toHaveLength(before);
  });

  it('is still waited for when the server is away', async () => {
    await askForCode();
    answers[OPEN] = unreachable;
    await pass(30_000);
    expect(heading()).toBe("Check your practice's inbox");
    answers[OPEN] = () => shown({ codesSent: 1 });
    await pass(30_000);
    expect(heading()).toContain('is asking');
  });

  it('is not sent twice when its answer was lost', async () => {
    await visit(`/upload#${TOKEN}`);
    answers[CODE] = unreachable;
    await press('Send me a code');
    expect(text()).toContain("We don't know whether the code was sent.");
    answers[CODE] = () => sent({ codeSent: false });
    await press('Send me a code');
    expect(bodies(CODE)).toEqual([
      { token: TOKEN, codesSent: 0 },
      { token: TOKEN, codesSent: 0 },
    ]);
    expect(heading()).toBe("Check your practice's inbox");
  });

  it.each([
    [422, 'not-a-code', {}, 'The code has 6 digits.'],
    [422, 'wrong-code', { triesLeft: 4 }, '4 tries left.'],
    [422, 'wrong-code', { triesLeft: 1 }, '1 try left.'],
    [422, 'code-too-old', {}, "That code doesn't work any more."],
    [
      429,
      'too-many-tries',
      { nextAt: new Date(2026, 11, 24, 9, 5).toISOString() },
      'You can try again at 9:05',
    ],
    [503, 'temporarily-unavailable', {}, "We couldn't check it."],
    [429, 'too-many-calls', {}, "We couldn't check it."],
  ])('refused with %i %s says %o %s', async (status, code, more, words) => {
    await askForCode();
    answers[ENTER] = () => problem(status, code, more);
    await type('111111');
    expect(text()).toContain(words);
    expect(field().value).toBe('111111');
    expect(document.activeElement).toBe(field());
  });

  it('says the next full minute, not one that is still too early', async () => {
    await askForCode();
    const nextAt = new Date(2026, 11, 24, 9, 5, 1).toISOString();
    answers[ENTER] = () => problem(429, 'too-many-tries', { nextAt });
    await type('111111');
    expect(text()).toContain('You can try again at 9:06');
  });

  it('is typed once, also when the cookie from before had got too old', async () => {
    await askForCode();
    answers[ENTER] = () => {
      answers[ENTER] = () => open();
      return problem(422, 'cookies-needed');
    };
    await type('482913');
    expect(heading()).toBe('The request is open');
    expect(bodies(ENTER)).toHaveLength(2);
  });

  it('says that the browser keeps no cookies, and not that it was wrong', async () => {
    await askForCode();
    answers[ENTER] = () => problem(422, 'cookies-needed');
    await type('482913');
    expect(bodies(ENTER)).toHaveLength(2);
    expect(heading()).toBe('This browser blocks cookies');
  });

  it('that locked the link shows that at once', async () => {
    await askForCode();
    answers[ENTER] = () => problem(409, 'link-changed');
    answers[OPEN] = () => shown({ state: 'LOCKED' });
    await type('111111');
    expect(heading()).toBe('This link is locked');
  });
});

describe('an open request', () => {
  async function opened() {
    await askForCode();
    await type('482913');
  }

  it('warns a minute before it closes, and stays open when somebody presses', async () => {
    await opened();
    // The page asks all the time, which is nothing that somebody did.
    let left = 3600;
    answers[LOOK] = () =>
      Response.json({ secondsLeft: left, secondsUntilWarning: Math.max(0, left - 60) });
    for (left = 3585; left > 45; left -= 15) {
      await pass(15_000);
    }
    expect(bodies(STAY)).toHaveLength(0);
    expect(screen.getByRole('dialog').textContent).toContain('less than 1 minute');
    await press('I need more time');
    expect(bodies(STAY)).toHaveLength(1);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(heading()).toBe('The request is open');
  });

  it('says so when more time could not be asked for', async () => {
    await askForCode();
    answers[ENTER] = () => open({ visit: { secondsLeft: 60, secondsUntilWarning: 0 } });
    await type('482913');
    await pass(1000);
    answers[STAY] = unreachable;
    await press('I need more time');
    expect(screen.getByRole('dialog').textContent).toContain('can still close');
  });

  it('closes after its time, and opens again only when somebody presses', async () => {
    await askForCode();
    answers[ENTER] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 0 } });
    await type('482913');
    const before = asked.length;
    await pass(60_000);
    expect(heading()).toBe('The request has closed');
    expect(asked).toHaveLength(before);
    answers[OPEN] = () => shown();
    await press('Open it again');
    expect(heading()).toContain('is asking');
  });

  it('tells the server that somebody is there', async () => {
    await opened();
    fireEvent.keyDown(document.body, { key: 'a' });
    await pass(0);
    expect(bodies(STAY)).toHaveLength(0);
    await pass(15_000);
    expect(bodies(STAY)).toHaveLength(1);
    expect(bodies(LOOK)).toHaveLength(0);
  });

  it('shows what happened to the link when it was ended elsewhere', async () => {
    await opened();
    answers[LOOK] = () => problem(401, 'not-signed-in');
    answers[OPEN] = () => shown({ state: 'ENDED' });
    await pass(15_000);
    expect(heading()).toBe("This link doesn't work any more");
    // The page asked that by itself, so it opens nothing.
    expect(bodies(OPEN)[1]).toEqual({ token: TOKEN, reopen: false });
  });

  it('that was closed in another window stays closed until somebody presses', async () => {
    await opened();
    answers[LOOK] = () => problem(401, 'not-signed-in');
    await pass(15_000);
    expect(heading()).toBe('The request has closed');
    expect(text()).toContain("It isn't open in this browser any more.");
    const before = asked.length;
    await pass(60_000);
    expect(asked).toHaveLength(before);
    answers[OPEN] = () => open();
    await press('Open it again');
    expect(bodies(OPEN).at(-1)).toEqual({ token: TOKEN, reopen: true });
    expect(heading()).toBe('The request is open');
  });

  it('is asked about when somebody comes back to the window', async () => {
    await opened();
    expect(bodies(LOOK)).toHaveLength(0);
    fireEvent(document, new Event('visibilitychange'));
    await pass(0);
    expect(bodies(LOOK)).toHaveLength(1);
  });

  it('brought back whole by the Back button asks, and opens nothing', async () => {
    await opened();
    answers[OPEN] = () => shown();
    await comeBack();
    expect(bodies(OPEN)[1]).toEqual({ token: TOKEN, reopen: false });
    expect(heading()).toBe('The request has closed');
    // The second time, that is known.
    const before = asked.length;
    await comeBack();
    expect(asked).toHaveLength(before);
    expect(heading()).toBe('The request has closed');
  });

  it('gives way to a form in the same window, and is not asked for again', async () => {
    await opened();
    answers['POST forms/open'] = () => problem(403, 'link-refused');
    await paste('#form=invented-code');
    expect(heading()).toBe("This code doesn't work");
    expect(bodies(OPEN)).toHaveLength(1);
    const before = asked.length;
    await pass(60_000);
    expect(asked).toHaveLength(before);
  });

  it('gives way to a reference, which is never taken for a token', async () => {
    await opened();
    await paste('#reference=7KQ-4TX');
    expect(heading()).toBe('Please use the link in the email');
    expect(here()).toBe('/');
    expect(bodies(OPEN)).toHaveLength(1);
  });

  it('takes the place of a form in the same window', async () => {
    answers['POST forms/open'] = () => problem(403, 'link-refused');
    await visit('/upload#form=invented-code');
    expect(heading()).toBe("This code doesn't work");
    const forms = bodies('POST forms/open').length;
    await paste(`/upload#${TOKEN}`);
    expect(heading()).toContain('Red Gum Clinic');
    expect(here()).toBe(`/upload#open=${ONE}`);
    expect(bodies('POST forms/open')).toHaveLength(forms);
  });

  it('is asked about no more once something else is shown', async () => {
    await opened();
    const slow = late();
    answers[LOOK] = slow.answer;
    await pass(15_000);
    expect(bodies(LOOK)).toHaveLength(1);
    cleanup();
    slow.give(problem(401, 'not-signed-in'));
    await pass(60_000);
    expect(bodies(LOOK)).toHaveLength(1);
    expect(bodies(OPEN)).toHaveLength(1);
  });

  it('stays while this address calls too often, and asks once it may', async () => {
    await askForCode();
    answers[ENTER] = () => open({ visit: { secondsLeft: 120, secondsUntilWarning: 10 } });
    await type('482913');
    answers[LOOK] = () => tooMany();
    answers[STAY] = () => tooMany();
    await pass(15_000);
    expect(heading()).toBe('The request is open');
    expect(screen.getByRole('status').textContent).toBe('');
    await press('I need more time');
    expect(screen.getByRole('dialog').textContent).toContain('too much traffic from your network');
    // Not before the server said.
    expect(bodies(STAY)).toHaveLength(0);
    answers[STAY] = () => Response.json(HOUR);
    await pass(44_000);
    expect(bodies(STAY)).toHaveLength(0);
    await pass(1000);
    expect(bodies(STAY)).toHaveLength(1);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('stays while the server is away for a moment', async () => {
    await opened();
    answers[LOOK] = unreachable;
    await pass(15_000);
    expect(screen.getByRole('status').textContent).toContain('There is a problem');
    answers[LOOK] = () => Response.json(HOUR);
    await pass(15_000);
    expect(screen.getByRole('status').textContent).toBe('');
  });

  it('can be closed', async () => {
    await opened();
    await press('Close the request');
    expect(bodies(LEAVE)).toHaveLength(1);
    expect(heading()).toBe("You've closed the request");
    // Loading the page again opens nothing.
    expect(here()).toBe('/upload');
    await pass(60_000);
    expect(bodies(LOOK)).toHaveLength(0);
  });
});

describe('closing the request', () => {
  it('is said only once the server did it', async () => {
    await askForCode();
    await type('482913');
    const slow = late();
    answers[LEAVE] = slow.answer;
    await press('Close the request');
    expect(heading()).toBe('The request is open');
    expect(screen.getByRole('button', { name: 'Closing the request' })).toBeTruthy();
    slow.give(new Response(null, { status: 204 }));
    await pass(0);
    expect(heading()).toBe("You've closed the request");
  });

  it.each([unreachable, () => tooMany(), () => problem(503, 'temporarily-unavailable')])(
    'that failed says so, and can be tried again',
    async (answer) => {
      await askForCode();
      await type('482913');
      answers[LEAVE] = answer;
      await press('Close the request');
      expect(heading()).toBe('The request may still be open');
      answers[LEAVE] = () => new Response(null, { status: 204 });
      await press('Try again');
      expect(bodies(LEAVE)).toHaveLength(2);
      expect(heading()).toBe("You've closed the request");
    },
  );
});

/** Q-50. */
describe('another request in the same window', () => {
  const second = (more = {}) => shown({ link: TWO, practice: HILL, ...more });

  it('takes the place of the first one, whose late answers change nothing', async () => {
    await askForCode();
    const slow = late();
    answers[ENTER] = slow.answer;
    await type('482913');
    answers[OPEN] = () => second();
    await paste(`#${OTHER}`);
    expect(heading()).toBe("Hill Rooms is asking for a patient's records");
    slow.give(open());
    await pass(0);
    expect(heading()).toBe("Hill Rooms is asking for a patient's records");
    expect(text()).not.toContain('Red Gum');
    expect(here()).toBe(`/upload#open=${TWO}`);
    // What is pressed now is about the second one, with its own token.
    answers[`POST links/${TWO}/code`] = () => second({ codesSent: 1, codeOpen: true });
    await press('Send me a code');
    expect(bodies(`POST links/${TWO}/code`)).toEqual([{ token: OTHER, codesSent: 0 }]);
    expect(field().value).toBe('');
  });

  it('comes before a link that is still being opened', async () => {
    const slow = late();
    answers[OPEN] = slow.answer;
    await visit(`/upload#${TOKEN}`);
    answers[OPEN] = () => second();
    await paste(`#${OTHER}`);
    slow.give(shown());
    await pass(0);
    expect(heading()).toContain('Hill Rooms');
    expect(here()).toBe(`/upload#open=${TWO}`);
  });

  it('is left with the Back button', async () => {
    await askForCode();
    await type('482913');
    answers[OPEN] = () => second();
    await paste(`#${OTHER}`);
    answers[RESUME] = () => open();
    await paste(`#open=${ONE}`);
    expect(heading()).toBe('The request is open');
    expect(text()).toContain('Red Gum Clinic');
  });
});

/** From the box on the website (Story 6.7), until Story 3.6. */
describe('a reference', () => {
  it.each(['/#reference=7KQ-4TX', '/#reference=%E0%A4%A', '/upload#reference=%3Cb%3E'])(
    'at %s is removed, and neither shown nor sent',
    async (address) => {
      const entries = window.history.length;
      await visit(address);
      expect(here()).toBe('/');
      expect(window.history.length).toBe(entries);
      expect(heading()).toBe('Please use the link in the email');
      expect(text()).not.toMatch(/7KQ|%|</);
      expect(asked).toEqual([]);
    },
  );

  it('is removed also when it is typed into the same window again', async () => {
    await visit('/#reference=7KQ-4TX');
    await paste('#reference=ABC-123');
    expect(here()).toBe('/');
    expect(text()).not.toContain('ABC');
  });

  it('gives way to a form', async () => {
    await visit('/#reference=7KQ-4TX');
    answers['POST forms/open'] = () => problem(403, 'link-refused');
    await paste('#form=invented-code');
    expect(heading()).toBe("This code doesn't work");
  });
});
