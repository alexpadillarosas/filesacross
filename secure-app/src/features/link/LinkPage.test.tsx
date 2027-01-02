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
const PATIENT = {
  name: 'Zoë Nguyễn',
  dateOfBirth: '1961-04-03',
  previousName: 'Zoë Example',
  phone: '0491 570 006',
  email: 'zoe@patient.example',
};
const OPENED = `The records of ${PATIENT.name}`;
const LINES = [
  { kind: 'PARAGRAPH', text: 'Red Gum Clinic would like to have a copy.' },
  { kind: 'HEADING', text: 'Signature' },
  { kind: 'DETAIL', label: 'Name', text: 'Zoë Nguyễn' },
  { kind: 'DETAIL', label: 'Is this right?', text: 'Yes, this is right' },
  {
    kind: 'DRAWING',
    strokes: [
      [100, 200, 400, 100],
      [800, 50],
    ],
  },
];
/** What was sent. */
const request = (more = {}) =>
  Response.json({
    ...{ reference: '7KQ-4TX', urgent: false, practice: RED_GUM, software: 'Invented Records 7' },
    ...{ patient: PATIENT, helper: null, signer: null, formState: 'READY' },
    form: { oldPractice: 'Possum Rooms', lines: LINES, printable: true },
    ...{ answers: ['NEEDS_HELP', 'PHONE_FIRST', 'NOT_A_PATIENT', 'CANNOT_SEND'], usbRefused: true },
    ...more,
  });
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
const REQUEST = `POST links/${ONE}/request`;
const COPY = `POST links/${ONE}/signed-form`;
const SCAN = `POST links/${ONE}/paper-form`;
const RELEASED = `POST links/${ONE}/released`;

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
/** As the browser says it when the page goes elsewhere. */
async function goElsewhere() {
  fireEvent(window, new Event('pagehide'));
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
    [REQUEST]: () => request(),
    [RELEASED]: () => Response.json({ released: false, files: [], leftOut: [] }),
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
    ['EXPIRED', RED_GUM, 'This request has ended', 'The time to send these records is over.'],
    ['EXPIRED', RED_GUM, 'This request has ended', 'please phone Red Gum Clinic on (02) 5550 1234'],
    ['STOPPED', RED_GUM, 'This request has ended', "Please don't send anything for it."],
    ['STOPPED', RED_GUM, 'This request has ended', 'please phone Red Gum Clinic on (02) 5550 1234'],
    ['STOPPED', null, 'This request is on hold', "It can't be used for now."],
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
    expect(heading()).toBe(OPENED);
    expect(here()).toBe(`/upload#open=${ONE}`);
  });

  it('needs the link where it is not', async () => {
    answers[RESUME] = () => problem(403, 'link-refused');
    await visit(`/upload#open=${ONE}`);
    expect(heading()).toBe('Please open the link again');
    expect(screen.getByRole('link', { name: 'Type the reference' }).getAttribute('href')).toBe(
      '/#reference=',
    );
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe('Received a request for records?');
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
    expect(heading()).toBe(OPENED);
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
    expect(screen.getByRole('link', { name: 'Type the reference' }).getAttribute('href')).toBe(
      '/#reference=',
    );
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
    expect(heading()).toBe(OPENED);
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
    expect(heading()).toBe(OPENED);
    expect(text()).toContain('Red Gum Clinic');
  });
});

/** Everything about the Patient that the page can know. */
const FACTS = ['Zoë', 'Nguy', '1961', '0491', 'zoe@', 'Invented Records'];
function expectNothingOfThePatient() {
  const all =
    document.documentElement.outerHTML +
    window.location.href +
    JSON.stringify([window.history.state, localStorage, sessionStorage]);
  FACTS.forEach((fact) => {
    expect(all).not.toContain(fact);
  });
  expect(document.title).not.toMatch(/Zoë/);
}

describe('what was sent', () => {
  let saved: { name: string; content: Blob }[];
  /** Of the files that the browser got and that the page still holds. */
  let held: string[];
  beforeEach(() => {
    saved = [];
    held = [];
    const blobs = new Map<string, Blob>();
    // jsdom has neither.
    Object.assign(URL, {
      createObjectURL: (content: Blob) => {
        const address = `blob:invented-${blobs.size}`;
        blobs.set(address, content);
        held.push(address);
        return address;
      },
      revokeObjectURL: (address: string) => {
        held = held.filter((one) => one !== address);
      },
    });
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      saved.push({ name: this.download, content: blobs.get(this.href) ?? new Blob() });
    });
  });
  async function opened() {
    answers[OPEN] = () => open();
    await visit(`/upload#${TOKEN}`);
  }
  const pdf = () => new Response('%PDF', { headers: { 'Content-Type': 'application/pdf' } });
  const DOWNLOAD = 'Download signed form (PDF)';

  it('says why the form has another name for the Old Practice', async () => {
    const form = { oldPractice: 'Possum Rooms', lines: LINES, printable: true };
    answers[REQUEST] = () => request({ form: { ...form, sameAs: 'Possum Street Clinic' } });
    await opened();
    expect(text()).toContain(
      'The form has the name Possum Rooms. That is another name for Possum Street Clinic.',
    );
    cleanup();
    answers[REQUEST] = () => request({ form });
    await opened();
    expect(text()).not.toContain('another name');
  });

  it('is shown once the link is open, and not before', async () => {
    const slow = late();
    answers[REQUEST] = slow.answer;
    await opened();
    expect(heading()).toBe('Opening the request');
    expectNothingOfThePatient();
    slow.give(request({ urgent: true }));
    await pass(0);
    expect(heading()).toBe(OPENED);
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
    for (const words of [
      'This request is urgent.',
      'Date of birth3 April 1961',
      'Previous nameZoë Example',
      'Reference7KQ-4TX',
      'Red Gum Clinic is asking for these records. You can phone them on (02) 5550 1234.',
      'Red Gum Clinic uses Invented Records 7. An XML export is best. A PDF is fine too.',
      'If you charge a fee, the patient pays it, not Red Gum Clinic.',
      'Zoë Nguyễn signed the form.',
      'Contact detailsContact the patient using the details on your file, not only those on this form.' +
        'NameZoë NguyễnPhone0491 570 006Emailzoe@patient.example',
      'Copy of the signed form for Possum Rooms',
      'Is this right?Yes, this is right',
      "You can't send the records on this page yet. Until you can, please phone Red Gum Clinic on (02) 5550 1234.",
    ]) {
      expect(text()).toContain(words);
    }
    expect(screen.getByRole('img', { hidden: true }).innerHTML).toContain(
      'M100 200L400 100M800 50l0 0',
    );
    expect(document.title).not.toContain('Zoë');
    expect(here()).toBe(`/upload#open=${ONE}`);
    expect(JSON.stringify([window.history.state, localStorage, sessionStorage])).not.toContain(
      'Zoë',
    );
  });

  it('says what is still missing, as text and never anywhere else', async () => {
    const message = 'Page 2 for <b>Zoë</b>\nand the blood test';
    answers[REQUEST] = () => request({ asked: { message, at: '2026-12-26T01:00:00Z' } });
    await opened();
    expect(screen.getByRole('heading', { level: 2, name: 'Red Gum Clinic needs more files' }));
    const shown = screen.getByText((_, element) => element?.textContent === message, {
      selector: 'bdi',
    });
    expect(shown.children).toHaveLength(0);
    expect(text()).toContain('Asked on 26 December 2026.Please send only what is asked for here.');
    // The practice can be without what came before, and the page doesn't say that anything did.
    expect(text()).not.toContain('sent before');
    expect(document.title).not.toContain('Page 2');
    expect(
      JSON.stringify([here(), window.history.state, localStorage, sessionStorage]),
    ).not.toContain('blood');
    cleanup();
    answers[REQUEST] = () => request();
    await opened();
    expect(text()).not.toContain('more files');
  });

  it('says less when less is known', async () => {
    answers[REQUEST] = () =>
      request({
        software: null,
        patient: { ...PATIENT, previousName: null, email: null },
      });
    await opened();
    expect(text()).toContain('An XML export is best. A PDF is fine too.');
    for (const words of [' uses ', 'urgent', 'Previous name', 'Email']) {
      expect(text()).not.toContain(words);
    }
  });

  it.each([
    ['PARENT', null, 'Sam Signer signed the form for Zoë Nguyễn, as a parent.'],
    ['GUARDIAN', null, 'Sam Signer signed the form for Zoë Nguyễn, as a guardian.'],
    [
      'ATTORNEY',
      null,
      'Sam Signer signed the form for Zoë Nguyễn, as an attorney under a power of attorney.',
    ],
    [
      'OTHER',
      'Executor <friend>',
      'Sam Signer signed the form for Zoë Nguyễn.Signs as, in their own wordsExecutor <friend>',
    ],
  ])('says who signed as %s', async (authority, words, sentence) => {
    const signer = {
      name: 'Sam Signer',
      authority,
      words,
      phone: null,
      email: 'sam@signer.example',
    };
    answers[REQUEST] = () => request({ signer });
    await opened();
    expect(text()).toContain(sentence);
    expect(text()).toContain('zoe@patient.exampleNameSam SignerEmailsam@signer.example');
  });

  it('says who helped', async () => {
    answers[REQUEST] = () => request({ helper: 'Hal Helper' });
    await opened();
    expect(text()).toContain('Zoë Nguyễn signed the form. Hal Helper helped.');
  });

  it('names nobody when the form changed', async () => {
    answers[REQUEST] = () =>
      request({ formState: 'CHANGED', patient: null, software: null, form: null });
    await opened();
    expect(heading()).toBe("This request can't be shown");
    expect(text()).toContain(
      'Please phone Red Gum Clinic on (02) 5550 1234, and tell them the Reference 7KQ-4TX.',
    );
    expect(screen.queryByRole('button', { name: DOWNLOAD })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    expectNothingOfThePatient();
  });

  it('is there without the form while that can not be read, and is asked for again', async () => {
    answers[REQUEST] = () => request({ formState: 'NOT_NOW', form: null });
    await opened();
    expect(heading()).toBe(OPENED);
    expect(text()).toContain("We can't show the signed form at the moment.");
    expect(screen.queryByRole('button', { name: DOWNLOAD })).toBeNull();
    answers[REQUEST] = () => request();
    await press('Try again');
    expect(screen.getByRole('button', { name: DOWNLOAD })).toBeTruthy();
  });

  it('keeps everything else while the form is asked for again, and when that fails', async () => {
    answers[REQUEST] = () => request({ formState: 'NOT_NOW', form: null });
    await opened();
    const slow = late();
    answers[REQUEST] = slow.answer;
    await press('Try again');
    expect(heading()).toBe(OPENED);
    await press('Getting the signed form');
    expect(bodies(REQUEST)).toHaveLength(2);
    slow.give(problem(503, 'temporarily-unavailable'));
    await pass(0);
    expect(heading()).toBe(OPENED);
    expect(text()).toContain("We still can't show the signed form. Please try again later.");
    answers[REQUEST] = () => tooMany();
    await press('Try again');
    expect(heading()).toBe(OPENED);
    expect(text()).toContain("We still can't show the signed form, because there's too much");
    // An answer without the form is no better.
    answers[REQUEST] = () => request({ formState: 'NOT_NOW', form: null });
    await press('Try again');
    expect(text()).toContain("We still can't show the signed form. Please try again later.");
    answers[REQUEST] = () => request();
    await press('Try again');
    expect(text()).not.toContain("can't show the signed form");
    expect(screen.getByRole('button', { name: DOWNLOAD })).toBeTruthy();
  });

  it('that the server refuses again and again ends with a message', async () => {
    let asks = 0;
    answers[REQUEST] = () => {
      // Or a page that never stops would never let this test end.
      if (++asks > 5) {
        throw new Error('Asked too often');
      }
      return problem(401, 'not-signed-in');
    };
    await opened();
    await pass(1000);
    expect(heading()).toBe("We couldn't get the request");
    expect(asks).toBe(2);
    // Somebody who presses starts from the beginning.
    answers[REQUEST] = () => {
      answers[REQUEST] = () => request();
      return problem(401, 'not-signed-in');
    };
    await press('Try again');
    expect(heading()).toBe(OPENED);
  });

  it('is there with the form unfolded when the page is printed', async () => {
    await opened();
    const form = document.querySelector('details');
    expect(form?.open).toBe(false);
    fireEvent(window, new Event('beforeprint'));
    expect(form?.open).toBe(true);
    fireEvent(window, new Event('afterprint'));
    expect(form?.open).toBe(false);
    // What somebody unfolded stays so.
    form?.setAttribute('open', '');
    fireEvent(window, new Event('beforeprint'));
    fireEvent(window, new Event('afterprint'));
    expect(form?.open).toBe(true);
  });

  it.each([
    [unreachable, 'may still be open in this browser. Please try again.'],
    [() => tooMany(), "there's too much traffic from your network at the moment."],
    [() => problem(503, 'temporarily-unavailable'), 'may still be open in this browser.'],
  ])('that could not be asked for says so, and is asked for again', async (answer, words) => {
    answers[REQUEST] = answer;
    await opened();
    expect(heading()).toBe("We couldn't get the request");
    expect(text()).toContain(words);
    answers[REQUEST] = () => request();
    await press('Try again');
    expect(heading()).toBe(OPENED);
  });

  it('does not stop the questions about the time while it is on its way', async () => {
    const slow = late();
    answers[REQUEST] = slow.answer;
    await opened();
    await pass(15_000);
    expect(bodies(LOOK)).toHaveLength(1);
    slow.give(request());
    await pass(0);
    expect(heading()).toBe(OPENED);
  });

  it('that arrives after the link was closed is not shown', async () => {
    const slow = late();
    answers[REQUEST] = slow.answer;
    await opened();
    await press('Close the request');
    slow.give(request());
    await pass(0);
    expect(heading()).toBe("You've closed the request");
    expectNothingOfThePatient();
  });

  describe('and is closed', () => {
    const gone = () => new Response(null, { status: 204 });
    const refused = () => problem(401, 'not-signed-in');

    describe.each([
      ['the Request', REQUEST],
      ['the PDF', COPY],
    ])('while %s is on its way', (_, what) => {
      /** Presses "Close", with both answers still to come. */
      async function closing() {
        const answer = late();
        const leave = late();
        if (what === REQUEST) {
          answers[REQUEST] = answer.answer;
        }
        await opened();
        if (what === COPY) {
          answers[COPY] = answer.answer;
          await press(DOWNLOAD);
        }
        answers[LEAVE] = leave.answer;
        await press('Close the request');
        return { answer, leave };
      }
      const good = () => (what === REQUEST ? request() : pdf());
      const expectClosed = () => {
        expect(heading()).toBe("You've closed the request");
        expect(here()).toBe('/upload');
        expect(saved).toEqual([]);
        // Nothing opened it again.
        expect(bodies(OPEN)).toHaveLength(1);
        expectNothingOfThePatient();
      };

      it.each([
        ['a good', good],
        ['a refused', refused],
      ])('stays closed with %s answer before the one about closing', async (_, late) => {
        const { answer, leave } = await closing();
        answer.give(late());
        await pass(0);
        expect(saved).toEqual([]);
        expect(bodies(OPEN)).toHaveLength(1);
        if (what === REQUEST) {
          expectNothingOfThePatient();
        }
        leave.give(gone());
        await pass(0);
        expectClosed();
      });

      it.each([
        ['a good', good],
        ['a refused', refused],
      ])('stays closed with %s answer after the one about closing', async (_, late) => {
        const { answer, leave } = await closing();
        leave.give(gone());
        await pass(0);
        answer.give(late());
        await pass(0);
        expectClosed();
      });
    });

    it('also when its time ends before the answer', async () => {
      answers[OPEN] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 0 } });
      await visit(`/upload#${TOKEN}`);
      const leave = late();
      answers[LEAVE] = leave.answer;
      await press('Close the request');
      await pass(11_000);
      expect(heading()).toBe('The request has closed');
      leave.give(gone());
      await pass(0);
      expect(heading()).toBe("You've closed the request");
      expect(here()).toBe('/upload');
    });

    it('but not when somebody opened it again before the answer', async () => {
      answers[OPEN] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 0 } });
      await visit(`/upload#${TOKEN}`);
      const leave = late();
      answers[LEAVE] = leave.answer;
      await press('Close the request');
      await pass(11_000);
      answers[OPEN] = () => open();
      await press('Open it again');
      leave.give(gone());
      await pass(0);
      expect(heading()).toBe(OPENED);
      expect(here()).toBe(`/upload#open=${ONE}`);
    });

    it('and nothing can be downloaded any more from the press on', async () => {
      await opened();
      answers[LEAVE] = late().answer;
      await press('Close the request');
      await press(DOWNLOAD);
      expect(bodies(COPY)).toEqual([]);
    });
  });

  describe('is dropped when the page goes elsewhere', () => {
    it('before the Request is there', async () => {
      const slow = late();
      answers[REQUEST] = slow.answer;
      await opened();
      await goElsewhere();
      slow.give(request());
      await pass(0);
      expectNothingOfThePatient();
    });

    it('before the PDF is there', async () => {
      await opened();
      const slow = late();
      answers[COPY] = slow.answer;
      await press(DOWNLOAD);
      await goElsewhere();
      slow.give(pdf());
      await pass(0);
      expect(saved).toEqual([]);
      expectNothingOfThePatient();
    });
  });

  it('of one link is never shown for another', async () => {
    const slow = late();
    answers[REQUEST] = slow.answer;
    await opened();
    answers[OPEN] = () => shown({ link: TWO, practice: HILL, visit: HOUR });
    answers[`POST links/${TWO}/request`] = () =>
      request({ practice: HILL, patient: { ...PATIENT, name: 'Bo Other' } });
    await paste(`#${OTHER}`);
    slow.give(request());
    await pass(0);
    expect(heading()).toBe('The records of Bo Other');
    expect(text()).not.toContain('Red Gum Clinic is asking');
  });

  describe('leaves nothing on the page', () => {
    it.each([
      ['ENDED', "This link doesn't work any more"],
      ['EXPIRED', 'This request has ended'],
      ['STOPPED', 'This request has ended'],
      ['ON_HOLD', 'This request is on hold'],
      ['LOCKED', 'This link is locked'],
    ])('when it is %s', async (state, title) => {
      await opened();
      answers[LOOK] = () => problem(401, 'not-signed-in');
      answers[OPEN] = () => shown({ state });
      await pass(15_000);
      expect(heading()).toBe(title);
      expectNothingOfThePatient();
    });

    it('when it is asked for and has ended', async () => {
      answers[REQUEST] = () => {
        answers[OPEN] = () => shown({ state: 'ENDED' });
        return problem(401, 'not-signed-in');
      };
      await opened();
      expect(heading()).toBe("This link doesn't work any more");
    });

    it('when its time is over', async () => {
      answers[OPEN] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 0 } });
      await visit(`/upload#${TOKEN}`);
      expect(heading()).toBe(OPENED);
      await pass(11_000);
      expect(heading()).toBe('The request has closed');
      expectNothingOfThePatient();
    });

    it('when it is closed', async () => {
      await opened();
      await press('Close the request');
      expectNothingOfThePatient();
    });

    /** Before the browser keeps the page, or its picture would come back with it. */
    it('when somebody goes elsewhere, and comes back with the Back button', async () => {
      await opened();
      fireEvent(window, new Event('pagehide'));
      await pass(0);
      expectNothingOfThePatient();
      answers[OPEN] = () => shown({ state: 'ENDED' });
      await comeBack();
      expectNothingOfThePatient();
      expect(heading()).toBe("This link doesn't work any more");
    });

    it('and shows it again when it is still open then', async () => {
      await opened();
      fireEvent(window, new Event('pagehide'));
      await comeBack();
      expect(bodies(OPEN).at(-1)).toEqual({ token: TOKEN, reopen: false });
      expect(heading()).toBe(OPENED);
    });
  });

  describe('as a PDF', () => {
    it('is saved by its Reference', async () => {
      await opened();
      const slow = late();
      answers[COPY] = slow.answer;
      await press(DOWNLOAD);
      await press('Getting the PDF');
      expect(bodies(COPY)).toHaveLength(1);
      slow.give(pdf());
      await pass(0);
      expect(saved.map(({ name }) => name)).toEqual(['signed-form-7KQ-4TX.pdf']);
      expect(saved[0]?.content.size).toBe(4);
      expect(text()).toContain(
        "Your browser has the PDF. If you can't find it, download it again.",
      );
    });

    it('that has boxes says so beside the button', async () => {
      answers[REQUEST] = () =>
        request({ form: { oldPractice: 'Possum Rooms', lines: LINES, printable: false } });
      await opened();
      expect(text()).toContain("The PDF can't show some letters");
    });

    it.each([
      [unreachable, "We couldn't get the PDF. Please try again."],
      [() => problem(503, 'temporarily-unavailable'), "We couldn't get the PDF."],
      [() => tooMany(), "The PDF wasn't downloaded, because there's too much traffic"],
      [
        () => problem(429, 'copy-limit', { nextAt: new Date(2026, 11, 24, 9, 5).toISOString() }),
        'You can download it again at 9:05',
      ],
      [() => problem(429, 'copy-limit'), "We couldn't get the PDF. Please try again."],
      [() => problem(429, 'copy-limit', { nextAt: 'soon' }), "We couldn't get the PDF."],
    ])('that did not come says why, and can be tried again', async (answer, words) => {
      await opened();
      answers[COPY] = answer;
      await press(DOWNLOAD);
      expect(text()).toContain(words);
      expect(saved).toEqual([]);
      answers[COPY] = pdf;
      await press(DOWNLOAD);
      expect(text()).not.toContain(words);
      expect(saved).toHaveLength(1);
    });

    it.each([
      [new Date(2026, 11, 24, 23, 40), /again at 11:40.pm\./],
      [new Date(2026, 11, 25, 9, 5), /again at 9:05.am on Friday 25 December\./],
      // It is said as the next full minute, which is another day.
      [new Date(2026, 11, 24, 23, 59, 30), /again at 12:00.am on Friday 25 December\./],
    ])('that comes again at %s says the day unless that is today', async (nextAt, words) => {
      vi.setSystemTime(new Date(2026, 11, 24, 14, 30));
      await opened();
      answers[COPY] = () => problem(429, 'copy-limit', { nextAt: nextAt.toISOString() });
      await press(DOWNLOAD);
      expect(text()).toMatch(words);
    });

    it('is held until the next one, and not for ever', async () => {
      await opened();
      answers[COPY] = pdf;
      await press(DOWNLOAD);
      expect(held).toEqual(['blob:invented-0']);
      await press(DOWNLOAD);
      expect(held).toEqual(['blob:invented-1']);
      // Somebody whom the browser asked where to save it can take a while.
      await pass(9 * 60_000);
      expect(held).toEqual(['blob:invented-1']);
      await pass(60_000);
      expect(held).toEqual([]);
    });

    it.each([
      ['closed', () => press('Close the request')],
      ['left', goElsewhere],
    ])('is not held once the page is %s', async (_, leave) => {
      await opened();
      answers[COPY] = pdf;
      await press(DOWNLOAD);
      expect(held).toHaveLength(1);
      await leave();
      expect(held).toEqual([]);
    });

    it('of a form that changed shows that', async () => {
      await opened();
      answers[COPY] = () => problem(409, 'signed-form-changed');
      answers[REQUEST] = () =>
        request({ formState: 'CHANGED', patient: null, software: null, form: null });
      await press(DOWNLOAD);
      expect(heading()).toBe("This request can't be shown");
      expectNothingOfThePatient();
    });

    it('is not saved when the link ended meanwhile', async () => {
      await opened();
      answers[COPY] = () => problem(401, 'not-signed-in');
      answers[OPEN] = () => shown({ state: 'ON_HOLD' });
      await press(DOWNLOAD);
      expect(heading()).toBe('This request is on hold');
      expect(saved).toEqual([]);
    });

    it('that comes after the request was closed is not saved', async () => {
      await opened();
      const slow = late();
      answers[COPY] = slow.answer;
      await press(DOWNLOAD);
      await press('Close the request');
      slow.give(pdf());
      await pass(0);
      expect(saved).toEqual([]);
    });
  });

  describe('signed on paper', () => {
    const SHOW = 'Show the signed form';
    const CHECKED = 'Red Gum Clinic checked the scan.';
    const scan = () =>
      new Response('scan', { headers: { 'Content-Type': 'application/octet-stream' } });
    const paper = (more = {}) => ({
      ...{ oldPractice: 'Possum Rooms', signedOn: '2026-12-21', kind: 'PNG', size: 4 },
      ...more,
    });
    const onPaper = (more = {}, rest = {}) => request({ form: null, paper: paper(more), ...rest });
    const place = () => screen.queryByRole('group', { name: 'The picture, which can be moved' });
    let drawn: { type: string; closed: boolean }[];
    let pen: { mockReturnValue: (canvas: CanvasRenderingContext2D) => unknown };

    beforeEach(() => {
      drawn = [];
      // jsdom draws nothing. The browsers show that the picture is seen.
      vi.stubGlobal('createImageBitmap', (content: Blob) => {
        const one = { type: content.type, closed: false };
        drawn.push(one);
        const close = () => {
          one.closed = true;
        };
        return Promise.resolve({ width: 40, height: 60, close });
      });
      pen = vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
      answers[REQUEST] = () => onPaper();
      answers[SCAN] = scan;
    });

    it('says what the practice says, and is not asked for by itself', async () => {
      await opened();
      expect(screen.getByRole('heading', { name: 'Signed on paper' })).toBeTruthy();
      expect(text()).toContain(
        `Red Gum Clinic says: signed on paper by Zoë Nguyễn on 21 December 2026. ${CHECKED}`,
      );
      expect(text()).not.toContain('signed the form.');
      expect(screen.queryByRole('button', { name: DOWNLOAD })).toBeNull();
      expect(screen.getByRole('button', { name: SHOW })).toBeTruthy();
      expect(bodies(SCAN)).toEqual([]);
      expect(place()).toBeNull();
    });

    it('with help says who helped', async () => {
      answers[REQUEST] = () => onPaper({}, { helper: 'Hal Helper' });
      await opened();
      expect(text()).toContain(
        `by Zoë Nguyễn on 21 December 2026, with the help of Hal Helper. ${CHECKED}`,
      );
    });

    it.each([
      ['PARENT', ', as a parent.'],
      ['GUARDIAN', ', as a guardian.'],
      ['ATTORNEY', ', as an attorney under a power of attorney.'],
      ['OTHER', '.'],
    ])('by somebody else as %s says so', async (authority, words) => {
      const signer = { name: 'Sam Signer', email: 'sam@signer.example', authority };
      answers[REQUEST] = () =>
        onPaper({}, { signer: authority === 'OTHER' ? { ...signer, words: 'An aunt' } : signer });
      await opened();
      expect(text()).toContain(
        `signed on paper by Sam Signer for Zoë Nguyễn on 21 December 2026${words} ${CHECKED}`,
      );
      expect(text().includes('Signs as, in their own wordsAn aunt')).toBe(authority === 'OTHER');
    });

    it('with an earlier name of the practice says so', async () => {
      answers[REQUEST] = () => onPaper({ sameAs: 'Possum Medical' });
      await opened();
      expect(text()).toContain(
        'The form has the name Possum Rooms. That is another name for Possum Medical.',
      );
    });

    it.each([
      ['PNG', 'image/png', 'png'],
      ['JPG', 'image/jpeg', 'jpg'],
    ])('as a %s is shown here, and saved only when asked', async (kind, type, ending) => {
      answers[REQUEST] = () => onPaper({ kind });
      await opened();
      const slow = late();
      answers[SCAN] = slow.answer;
      await press(SHOW);
      await press('Getting the signed form');
      expect(bodies(SCAN)).toHaveLength(1);
      slow.give(scan());
      await pass(0);
      expect(place()).toBeTruthy();
      expect(screen.getByRole('img', { name: 'Scan of the signed form' })).toBeTruthy();
      expect(text()).toContain(
        "a screen reader can't say what is on it. If you can't see it, please ask a colleague, or phone Red Gum Clinic on (02) 5550 1234.",
      );
      expect(drawn.at(-1)).toEqual({ type, closed: false });
      expect(saved).toEqual([]);
      await press('Save');
      expect(saved.map(({ name }) => name)).toEqual([`7KQ-4TX-form.${ending}`]);
      expect(text()).toContain('Your browser has the signed form.');
      // It was recorded once, when it came.
      expect(bodies(SCAN)).toHaveLength(1);
      await press('Save');
      expect(held).toHaveLength(1);
    });

    it('can be made larger and turned', async () => {
      await opened();
      await press(SHOW);
      const larger = () => screen.getByRole('button', { name: 'Larger' });
      expect(larger().getAttribute('aria-pressed')).toBe('false');
      await press('Larger');
      expect(larger().getAttribute('aria-pressed')).toBe('true');
      await press('Larger');
      expect(larger().getAttribute('aria-pressed')).toBe('false');
      const canvas = () => screen.getByRole<HTMLCanvasElement>('img');
      pen.mockReturnValue({
        translate: vi.fn(),
        rotate: vi.fn(),
        drawImage: vi.fn(),
      } as unknown as CanvasRenderingContext2D);
      await press('Turn');
      expect([canvas().width, canvas().height]).toEqual([60, 40]);
      await press('Turn');
      expect([canvas().width, canvas().height]).toEqual([40, 60]);
    });

    it('that the browser can not draw can still be saved', async () => {
      vi.stubGlobal('createImageBitmap', () => Promise.reject(new Error('invented')));
      await opened();
      await press(SHOW);
      expect(text()).toContain("This browser can't show the picture. You can still save it.");
      expect(place()).toBeNull();
      await press('Save');
      expect(saved).toHaveLength(1);
    });

    it('as a PDF is only ever saved', async () => {
      answers[REQUEST] = () => onPaper({ kind: 'PDF' });
      await opened();
      expect(screen.queryByRole('button', { name: SHOW })).toBeNull();
      await press('Save the signed form');
      expect(saved.map(({ name }) => name)).toEqual(['7KQ-4TX-form.pdf']);
      expect(place()).toBeNull();
      expect(drawn).toEqual([]);
    });

    it.each([
      [unreachable, "We couldn't get the signed form."],
      [() => problem(503, 'temporarily-unavailable'), "We couldn't get the signed form."],
      [() => tooMany(), "The signed form wasn't opened, because there's too much traffic"],
      [
        () => problem(429, 'copy-limit', { nextAt: new Date(2026, 11, 24, 9, 5).toISOString() }),
        'This form was opened too often. You can open it again at 9:05',
      ],
    ])('that did not come says why, and can be tried again', async (answer, words) => {
      await opened();
      answers[SCAN] = answer;
      await press(SHOW);
      expect(text()).toContain(words);
      expect(place()).toBeNull();
      answers[SCAN] = scan;
      await press(SHOW);
      expect(text()).not.toContain(words);
      expect(place()).toBeTruthy();
    });

    it.each([
      ['closed', () => press('Close the request')],
      ['left', goElsewhere],
    ])('leaves no picture when the page is %s', async (_, leave) => {
      await opened();
      await press(SHOW);
      expect(place()).toBeTruthy();
      await leave();
      expect(screen.queryByRole('img')).toBeNull();
      expect(drawn.every(({ closed }) => closed)).toBe(true);
      expectNothingOfThePatient();
      expect(localStorage).toHaveLength(0);
      expect(sessionStorage).toHaveLength(0);
    });

    it('that comes after the request was closed is not shown', async () => {
      await opened();
      const slow = late();
      answers[SCAN] = slow.answer;
      await press(SHOW);
      await press('Close the request');
      slow.give(scan());
      await pass(0);
      expect(drawn).toEqual([]);
      expectNothingOfThePatient();
    });

    it('that changed shows that', async () => {
      await opened();
      answers[SCAN] = () => problem(409, 'signed-form-changed');
      answers[REQUEST] = () =>
        request({ formState: 'CHANGED', patient: null, software: null, form: null });
      await press(SHOW);
      expect(heading()).toBe("This request can't be shown");
      expectNothingOfThePatient();
    });
  });
});

describe('an answer instead of the records', () => {
  const ANSWER = `POST links/${ONE}/answer`;
  const ANSWERED = `POST links/${ONE}/answered`;
  /** What was just given counts, as the server says it. */
  const done = () => Response.json({ answer: given().at(-1)?.kind, answers: [] });
  const ALL = ['NEEDS_HELP', 'PHONE_FIRST', 'NOT_A_PATIENT', 'CANNOT_SEND'];
  const KEPT = 'Your answer was kept. Red Gum Clinic can see it.';
  const did = (answered: boolean) => () => Response.json({ answered });
  const closed = () => problem(401, 'not-signed-in');
  const HELP = 'I need help uploading';
  const CANNOT = "I can't send this";
  const NOT_HERE = 'Not a patient here';
  const YES_NOT_HERE = 'Yes, not a patient here';
  const THANKS = 'Thank you. Red Gum Clinic can see your answer';
  const reason = () =>
    screen.getByRole<HTMLTextAreaElement>('textbox', { name: 'Is there anything to add?' });
  const write = (words: string) => fireEvent.change(reason(), { target: { value: words } });
  const has = (name: string) => screen.queryByRole('button', { name }) !== null;
  const given = () => bodies(ANSWER) as { kind: string; reason: string; press: string }[];

  beforeEach(async () => {
    answers[OPEN] = () => open();
    answers[ANSWER] = done;
    await visit(`/upload#${TOKEN}`);
  });
  async function refuse() {
    await press(CANNOT);
    await press(NOT_HERE);
  }

  it.each([
    [
      ...(['NEEDS_HELP', HELP, 'Ask Red Gum Clinic for help?', 'Yes, I need help', true] as const),
      'Red Gum Clinic can phone you and help you upload.',
    ],
    [
      ...(['PHONE_FIRST', 'Please phone us first', 'Ask Red Gum Clinic to phone you?'] as const),
      ...(['Yes, please phone us', true, 'Red Gum Clinic can phone your practice.'] as const),
    ],
    [
      ...(['NOT_A_PATIENT', NOT_HERE] as const),
      `Tell Red Gum Clinic that ${PATIENT.name} isn't your patient?`,
      ...([YES_NOT_HERE, false, "You don't need to do anything else."] as const),
    ],
    [
      ...(['CANNOT_SEND', "Can't send this"] as const),
      "Tell Red Gum Clinic that you can't send these records?",
      ...(["Yes, we can't send them", false, 'They may phone you.'] as const),
    ],
  ])('%s asks first, and says what is next', async (kind, name, title, yes, works, next) => {
    if (kind !== 'NEEDS_HELP') {
      await press(CANNOT);
      expect(heading()).toBe("Why can't you send it?");
      expect(has(HELP)).toBe(false);
    }
    await press(name);
    expect(heading()).toBe(title);
    expect(document.activeElement?.textContent).toBe(title);
    expect(text()).toContain(
      works
        ? 'The link will still work afterwards.'
        : "You won't be able to send files after this.",
    );
    expect(text()).toContain(
      "You can leave this empty. Use 500 characters at most. Please don't write medical details. Only Red Gum Clinic sees this.",
    );
    expect(text()).not.toContain(next);
    expect(given()).toEqual([]);
    write('Invented words');
    await press(yes);
    const press1 = given()[0]?.press;
    expect(press1).toMatch(/^[0-9a-f-]{36}$/);
    expect(given()).toEqual([{ kind, reason: 'Invented words', press: press1 }]);
    expect(text()).toContain(next);
    if (works) {
      expect(heading()).toBe(OPENED);
      expect(document.activeElement?.textContent).toBe(
        'Thank you. Red Gum Clinic can see your answer.',
      );
      expect(text()).toContain(`Your practice's answer: ${name}`);
      expect(text()).toContain('This link still works');
      expect(has(HELP)).toBe(false);
      expect(has(CANNOT)).toBe(false);
    } else {
      expect(heading()).toBe(THANKS);
      expect(text()).toContain("The link doesn't work any more.");
      expect(text()).toContain(
        'Was this a mistake? Please phone Red Gum Clinic on (02) 5550 1234.',
      );
      expect(text()).not.toContain(PATIENT.name);
      expect(text()).not.toContain('7KQ-4TX');
      expect(here()).toBe('/upload');
    }
    expect(text()).not.toContain('Invented words');
  });

  it('is not given when somebody goes back', async () => {
    await refuse();
    write('Typed for one answer');
    await press('Go back');
    await press("Can't send this");
    // The words were for the other one.
    expect(reason().value).toBe('');
    await press('Go back');
    await press('Go back');
    expect(heading()).toBe(OPENED);
    expect(given()).toEqual([]);
  });

  it('that counts already is there after the page is loaded again', async () => {
    cleanup();
    answers[RESUME] = () => open();
    answers[REQUEST] = () => request({ answer: 'PHONE_FIRST', answers: [] });
    await visit(`/upload#open=${ONE}`);
    expect(text()).toContain("Your practice's answer: Please phone us first");
    expect(text()).toContain('Red Gum Clinic can phone your practice.');
    expect(has(HELP)).toBe(false);
    expect(has(CANNOT)).toBe(false);
  });

  it('that was given before is shown instead, whoever gave it', async () => {
    answers[ANSWER] = () => problem(409, 'already-answered', { kind: 'PHONE_FIRST' });
    await press(HELP);
    await press('Yes, I need help');
    expect(text()).toContain(
      'Your answer wasn\'t kept, because this request was answered before. The answer that counts: "Please phone us first".',
    );
    expect(text()).toContain("Your practice's answer: Please phone us first");
    expect(has(CANNOT)).toBe(false);
  });

  it('that is the same one as before says that the new words were not kept', async () => {
    answers[ANSWER] = () => problem(409, 'already-answered', { kind: 'NEEDS_HELP' });
    await press(HELP);
    write('Nobody will read this');
    await press('Yes, I need help');
    expect(text()).toContain(
      'What you wrote now wasn\'t kept, because this request was answered with "I need help uploading" before.',
    );
    expect(text()).not.toContain('Thank you.');
    expect(has(HELP)).toBe(false);
  });

  it('that was kept before the practice let them go on leaves the buttons', async () => {
    answers[ANSWER] = unreachable;
    await press(HELP);
    await press('Yes, I need help');
    answers[ANSWER] = () => Response.json({ answer: null, answers: ALL });
    await press('Yes, I need help');
    expect(heading()).toBe(OPENED);
    expect(text()).toContain('Thank you. Red Gum Clinic can see your answer.');
    expect(text()).not.toContain("Your practice's answer");
    // Another question can be asked, and the news of the one before is over.
    await press(CANNOT);
    expect(heading()).toBe("Why can't you send it?");
  });

  it('that nobody can give now says whom to phone', async () => {
    answers[ANSWER] = () => problem(409, 'request-changed');
    await press(HELP);
    await press('Yes, I need help');
    expect(text()).toContain("because this request can't be answered at the moment.");
    expect(has(HELP)).toBe(false);
  });

  it('with too many words keeps them, and says so at the field', async () => {
    answers[ANSWER] = () => problem(422, 'reason-too-long');
    await refuse();
    write('Long');
    await press(YES_NOT_HERE);
    expect(reason().value).toBe('Long');
    expect(document.activeElement).toBe(reason());
    expect(text()).toContain('Use 500 characters at most.');
    answers[ANSWER] = done;
    write('Short');
    await press(YES_NOT_HERE);
    expect(given().at(-1)?.reason).toBe('Short');
    expect(heading()).toBe(THANKS);
  });

  it('is kept when this address calls too often', async () => {
    answers[ANSWER] = () => tooMany();
    await press(HELP);
    write('Kept');
    await press('Yes, I need help');
    expect(text()).toContain('too much traffic from your network');
    expect(reason().value).toBe('Kept');
    expect(reason().readOnly).toBe(false);
  });

  it('that was lost is sent again as the same one', async () => {
    answers[ANSWER] = unreachable;
    await press(HELP);
    write('Kept');
    await press('Yes, I need help');
    expect(text()).toContain("We don't know whether your answer arrived.");
    // Other words could be lost, because the first ones can have arrived.
    expect(reason().readOnly).toBe(true);
    answers[ANSWER] = done;
    await press('Yes, I need help');
    const [first, second] = given();
    expect(second).toEqual(first);
    expect(text()).toContain('Thank you.');
  });

  it('that was too long after a lost try can be changed', async () => {
    answers[ANSWER] = unreachable;
    await press(HELP);
    write('Long');
    await press('Yes, I need help');
    expect(reason().readOnly).toBe(true);
    answers[ANSWER] = () => problem(422, 'reason-too-long');
    await press('Yes, I need help');
    expect(reason().readOnly).toBe(false);
    answers[ANSWER] = done;
    write('Short');
    await press('Yes, I need help');
    expect(given().at(-1)?.reason).toBe('Short');
    expect(text()).toContain('Thank you.');
  });

  /** The link still works after it, but the visit ended while the answer was on its way. */
  it.each([
    [{ state: 'WORKS' }, "Red Gum Clinic is asking for a patient's records"],
    [{ state: 'LOCKED' }, 'This link is locked'],
    [{ state: 'ON_HOLD' }, 'This request is on hold'],
    [{ state: 'ENDED' }, "This link doesn't work any more"],
    [{ state: 'STOPPED' }, 'This request has ended'],
  ])('that was kept is known when the visit ended: %o', async (more, title) => {
    answers[ANSWER] = closed;
    answers[ANSWERED] = did(true);
    await press(HELP);
    answers[OPEN] = () => shown(more);
    await press('Yes, I need help');
    expect(bodies(ANSWERED)).toEqual([{ press: given()[0]?.press }]);
    expect(text()).toContain(KEPT);
    expect(text()).not.toContain(PATIENT.name);
    expect(text()).not.toContain('7KQ-4TX');
    if (more.state === 'WORKS') {
      expect(heading()).toBe('The request has closed');
      await press('Open it again');
      // Somebody wants it open now, so that is no news any more.
      expect(text()).not.toContain(KEPT);
    }
    expect(heading()).toBe(title);
  });

  it.each([
    ['its answer says so', done],
    ['its answer was lost', unreachable],
  ])('that was kept is known when the time ends meanwhile, and %s', async (_, answer) => {
    answers[OPEN] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 9 } });
    cleanup();
    await visit(`/upload#${TOKEN}`);
    const wait = late();
    answers[ANSWER] = () => wait.answer().then(answer);
    answers[ANSWERED] = did(true);
    await press(HELP);
    await press('Yes, I need help');
    await pass(11_000);
    expect(heading()).toBe('The request has closed');
    expect(text()).not.toContain(KEPT);
    wait.give(new Response());
    await pass(0);
    expect(heading()).toBe('The request has closed');
    expect(text()).toContain(KEPT);
    expect(text()).not.toContain(PATIENT.name);
  });

  it('that is a refusal gets its thanks when the time ends meanwhile', async () => {
    answers[OPEN] = () => open({ visit: { secondsLeft: 10, secondsUntilWarning: 9 } });
    cleanup();
    await visit(`/upload#${TOKEN}`);
    const wait = late();
    answers[ANSWER] = wait.answer;
    await refuse();
    await press(YES_NOT_HERE);
    await pass(11_000);
    expect(heading()).toBe('The request has closed');
    wait.give(done());
    await pass(0);
    expect(heading()).toBe(THANKS);
  });

  it('changes nothing in what somebody opened meanwhile', async () => {
    const wait = late();
    answers[ANSWER] = wait.answer;
    await refuse();
    await press(YES_NOT_HERE);
    answers[OPEN] = () => shown({ link: TWO, practice: HILL });
    await paste(`#${OTHER}`);
    expect(heading()).toContain('Hill Rooms is asking');
    wait.give(done());
    await pass(0);
    expect(heading()).toContain('Hill Rooms is asking');
    expect(here()).toBe(`/upload#open=${TWO}`);
  });

  it('that comes after the page was put away brings no patient back', async () => {
    const wait = late();
    answers[ANSWER] = wait.answer;
    await press(HELP);
    await press('Yes, I need help');
    await goElsewhere();
    wait.give(done());
    await pass(0);
    expect(document.body.innerHTML).not.toContain(PATIENT.name);
    expect(document.body.innerHTML).not.toContain('7KQ-4TX');
  });

  describe('while the form is on its way', () => {
    const noForm = () => request({ form: null, formState: 'NOT_NOW' });
    beforeEach(async () => {
      cleanup();
      answers[REQUEST] = noForm;
      await visit(`/upload#${TOKEN}`);
    });

    it('is not taken back by an older one', async () => {
      const wait = late();
      answers[REQUEST] = wait.answer;
      await press('Try again');
      await press(HELP);
      await press('Yes, I need help');
      wait.give(request());
      await pass(0);
      expect(text()).toContain("Your practice's answer: I need help uploading");
      expect(has(HELP)).toBe(false);
      // And the form is there.
      expect(text()).toContain(LINES[0]?.text);
    });

    it.each(['the form', 'the copy'])('is not lost when %s finds the link closed', async (what) => {
      const wait = late();
      const slow = late();
      if (what === 'the copy') {
        cleanup();
        answers[REQUEST] = () => request();
        await visit(`/upload#${TOKEN}`);
        answers[COPY] = wait.answer;
        await press('Download signed form (PDF)');
      } else {
        answers[REQUEST] = wait.answer;
        await press('Try again');
      }
      answers[ANSWER] = slow.answer;
      await refuse();
      await press(YES_NOT_HERE);
      const before = asked.length;
      // The refusal has ended the visit already, and this one hears of it first.
      wait.give(closed());
      await pass(0);
      expect(asked).toHaveLength(before);
      slow.give(done());
      await pass(0);
      expect(heading()).toBe(THANKS);
    });
  });

  it.each([
    ['its answer was lost', unreachable],
    ['a repeat finds the link closed', closed],
  ])('that ended the link is known when %s', async (_, answer) => {
    answers[ANSWER] = answer;
    answers[ANSWERED] = did(true);
    await refuse();
    await press(YES_NOT_HERE);
    expect(bodies(ANSWERED)).toEqual([{ press: given()[0]?.press }]);
    expect(heading()).toBe(THANKS);
  });

  it('is not said to count when it did not', async () => {
    answers[ANSWER] = closed;
    answers[ANSWERED] = did(false);
    await refuse();
    answers[OPEN] = () => shown({ state: 'ENDED' });
    await press(YES_NOT_HERE);
    expect(heading()).toBe("This link doesn't work any more");
    expect(text()).not.toContain('Thank you');
  });

  it('can be tried again when nobody says whether it counts', async () => {
    answers[ANSWER] = closed;
    answers[ANSWERED] = unreachable;
    await refuse();
    await press(YES_NOT_HERE);
    expect(text()).toContain("We don't know whether your answer arrived.");
    answers[ANSWERED] = did(true);
    await press(YES_NOT_HERE);
    expect(heading()).toBe(THANKS);
  });

  it('asks nothing more afterwards, and stays with the Back button', async () => {
    await refuse();
    await press(YES_NOT_HERE);
    const before = asked.length;
    answers[LOOK] = closed;
    await pass(60_000);
    await comeBack();
    expect(asked).toHaveLength(before);
    expect(heading()).toBe(THANKS);
  });

  it('stays on the page while the link is asked about', async () => {
    await press(HELP);
    write('Kept');
    await pass(16_000);
    expect(bodies(LOOK).length).toBeGreaterThan(0);
    expect(reason().value).toBe('Kept');
    await press('Yes, I need help');
    await pass(16_000);
    expect(text()).toContain('Thank you.');
  });

  it('leaves none of its words when the page goes elsewhere', async () => {
    await refuse();
    write('Nothing of this');
    await goElsewhere();
    expect(document.body.innerHTML).not.toContain('Nothing of this');
    await comeBack();
    expect(heading()).toBe(OPENED);
    await refuse();
    expect(reason().value).toBe('');
  });

  it('is not offered for a form that changed', async () => {
    cleanup();
    answers[REQUEST] = () => request({ formState: 'CHANGED', patient: null, form: null });
    await visit(`/upload#${TOKEN}`);
    expect(has(HELP)).toBe(false);
    expect(has(CANNOT)).toBe(false);
  });

  it('comes with the sentence about USB sticks only where the practice wants it', async () => {
    const SENTENCE = "Please don't post a USB stick. For security reasons we can't use them.";
    expect(text()).toContain(SENTENCE);
    cleanup();
    answers[REQUEST] = () => request({ usbRefused: false });
    await visit(`/upload#${TOKEN}`);
    expect(heading()).toBe(OPENED);
    expect(text()).not.toContain('USB');
  });
});

describe('a day for a reminder', () => {
  const REMINDER = `POST links/${ONE}/reminder`;
  const START = 'Remind me on…';
  const YES = 'Remind me';
  const TITLE = 'When should we remind you?';
  const DAYS = { first: '2026-12-25', last: '2027-01-23', chosen: null, comesOn: null };
  const CHOSEN = { ...DAYS, chosen: '2027-01-16', comesOn: '2027-01-18' };
  const SAID = "We'll remind you by email on Monday 18 January.";
  const day = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Day' });
  const write = (typed: string) => fireEvent.change(day(), { target: { value: typed } });
  const has = (name: string) => screen.queryByRole('button', { name }) !== null;
  const names = () => screen.getAllByRole('button').map((one) => one.textContent);

  beforeEach(() => {
    answers[OPEN] = () => open();
    answers[REQUEST] = () => request({ reminder: DAYS });
    answers[REMINDER] = () => Response.json(CHOSEN);
  });
  const opened = () => visit(`/upload#${TOKEN}`);

  it('is asked for first of the three, and kept', async () => {
    await opened();
    const all = names();
    expect(all.indexOf(START)).toBe(all.indexOf('I need help uploading') - 1);
    await press(START);
    expect(heading()).toBe(TITLE);
    expect(document.activeElement?.textContent).toBe(TITLE);
    expect(text()).toContain('It can be from Friday 25 December to Saturday 23 January.');
    expect(text()).toContain('You can still send the records at any time.');
    write('16/1/2027');
    await press(YES);
    expect(bodies(REMINDER)).toEqual([{ day: '16/1/2027' }]);
    expect(heading()).toBe(OPENED);
    expect(document.activeElement?.textContent).toBe('Thank you. The day is saved.');
    expect(text()).toContain(SAID);
    expect(has(START)).toBe(false);
    // Everything else can still be answered.
    expect(has('I need help uploading')).toBe(true);
    await press('Choose another day');
    expect(day().value).toBe('');
  });

  it('is there again after the page is loaded again, and never offered where none is possible', async () => {
    answers[REQUEST] = () => request({ reminder: CHOSEN });
    await opened();
    expect(text()).toContain(SAID);
    expect(has('Choose another day')).toBe(true);
    cleanup();
    answers[REQUEST] = () => request({ reminder: null });
    await opened();
    expect(heading()).toBe(OPENED);
    expect(text()).not.toContain('remind');
    expect(has(START)).toBe(false);
  });

  it('is not chosen when somebody goes back', async () => {
    await opened();
    await press(START);
    write('16/1/2027');
    await press('Go back');
    expect(heading()).toBe(OPENED);
    expect(bodies(REMINDER)).toEqual([]);
    expect(has(START)).toBe(true);
  });

  it.each([
    ['MISSING', 'Please type a day, from'],
    ['NO_SUCH_DAY', "This isn't a day in the calendar."],
    ['TOO_EARLY', 'This day is too early.'],
    ['TOO_LATE', 'This day is too late.'],
  ])('that is not possible stays in the field: %s', async (why, says) => {
    answers[REMINDER] = () =>
      problem(422, 'day-wrong', { why, first: '2026-12-26', last: '2027-01-24' });
    await opened();
    await press(START);
    write('30/2/2027');
    await press(YES);
    expect(heading()).toBe(TITLE);
    expect(day().value).toBe('30/2/2027');
    expect(document.activeElement).toBe(day());
    expect(day().getAttribute('aria-invalid')).toBe('true');
    expect(text()).toContain(says);
    expect(text()).toContain('Saturday 26 December');
    expect(text()).toContain('Sunday 24 January');
  });

  it.each([
    [unreachable, "We don't know whether this arrived. Please try again."],
    [() => tooMany(), "Nothing was saved, because there's too much traffic from your network"],
    [
      () => problem(429, 'date-limit', { nextAt: '2099-01-02T03:04:05Z' }),
      'Nothing was saved, because the day was changed too often. You can choose another one at',
    ],
  ])('can be tried again, %#', async (refusal: Answer, says) => {
    answers[REMINDER] = refusal;
    await opened();
    await press(START);
    write('16/1/2027');
    await press(YES);
    expect(document.activeElement?.textContent).toContain(says);
    answers[REMINDER] = () => Response.json(CHOSEN);
    await press(YES);
    expect(bodies(REMINDER)).toEqual([{ day: '16/1/2027' }, { day: '16/1/2027' }]);
    expect(text()).toContain(SAID);
    expect(text()).not.toContain(says);
  });

  it('that nobody can choose any more leads back to the request', async () => {
    answers[REMINDER] = () => problem(409, 'request-changed');
    await opened();
    await press(START);
    write('16/1/2027');
    await press(YES);
    expect(heading()).toBe(OPENED);
    expect(document.activeElement?.textContent).toContain('Nothing was saved, because no day');
    expect(has(START)).toBe(false);
  });

  it('shows what happened to the link when it is closed', async () => {
    answers[REMINDER] = () => problem(401, 'not-signed-in');
    await opened();
    await press(START);
    answers[OPEN] = () => shown({ state: 'ENDED' });
    await press(YES);
    expect(heading()).toBe("This link doesn't work any more");
    expect(text()).not.toContain(PATIENT.name);
  });

  it('is over once somebody answers', async () => {
    answers[REQUEST] = () => request({ reminder: CHOSEN });
    answers[`POST links/${ONE}/answer`] = () =>
      Response.json({ answer: 'NEEDS_HELP', answers: [] });
    await opened();
    await press('I need help uploading');
    await press('Yes, I need help');
    expect(text()).toContain('Thank you. Red Gum Clinic can see your answer.');
    expect(text()).not.toContain(SAID);
    expect(has('Choose another day')).toBe(false);
  });

  it('is kept when the form that was asked for before comes later', async () => {
    const form = late();
    answers[REQUEST] = () => request({ reminder: DAYS, form: null, formState: 'NOT_NOW' });
    await opened();
    answers[REQUEST] = form.answer;
    await press('Try again');
    await press(START);
    write('16/1/2027');
    await press(YES);
    form.give(request({ reminder: DAYS }));
    await pass(0);
    expect(text()).toContain(SAID);
    expect(has('See signed form') || text().includes('Copy of the signed form')).toBe(true);
  });
});

describe('after the practice received what was sent', () => {
  const yes = (leftOut: string[] = [], files = ['one']) =>
    Response.json({
      ...{ released: true, at: '2026-12-24T01:20:00Z', files, leftOut },
      address: 'records@possum.example',
    });

  it('says so in a browser that had it open, with nothing about the patient or the files', async () => {
    answers[RESUME] = () => shown({ state: 'ENDED' });
    answers[RELEASED] = () => yes();
    await visit(`/upload#open=${ONE}`);
    expect(heading()).toBe('Sent. No USB, no post office.');
    expect(document.activeElement?.textContent).toBe('Sent. No USB, no post office.');
    expect(text()).toContain(
      "Red Gum Clinic has your files now. We're emailing a receipt to your practice's inbox.",
    );
    expect(text()).toContain('You can close this page.');
    expect(text()).not.toMatch(/What you sent|Left out|May we email you|@/);
    expect(document.title).not.toContain('Sent');
    // Loaded again, it says the same.
    expect(here()).toBe(`/upload#open=${ONE}`);
  });

  it('says the same when the practice has confirmed them and none is kept any more', async () => {
    answers[RESUME] = () => shown({ state: 'ENDED' });
    answers[RELEASED] = () => yes([], []);
    await visit(`/upload#open=${ONE}`);
    expect(heading()).toBe('Sent. No USB, no post office.');
    expect(text()).toContain('Red Gum Clinic has your files now.');
    expect(screen.queryAllByRole('listitem')).toEqual([]);
    expect(text()).not.toMatch(/What you sent|Left out|0 files|deleted/);
  });

  it('also says what is missing, without a name', async () => {
    answers[RESUME] = () => shown({ state: 'ENDED' });
    answers[RELEASED] = () => yes(['VIRUS', 'PASSWORD', 'OTHER_PERSON']);
    await visit(`/upload#open=${ONE}`);
    expect(screen.getAllByRole('listitem').map((one) => one.textContent)).toEqual([
      'One file Not accepted: we found a virus',
      'One file Not accepted: this file has a password',
      'A file about somebody else Not accepted: this file seems to be for a different patient',
    ]);
    expect(text()).toContain('Red Gum Clinic knows that 3 files were left out.');
  });

  it('asks again only when somebody wants it while the server does not answer', async () => {
    answers[OPEN] = () => shown({ state: 'ENDED' });
    answers[RELEASED] = unreachable;
    await visit(`/upload#${TOKEN}`);
    expect(text()).not.toContain("This link doesn't work any more");
    answers[RELEASED] = () => yes();
    await press('Try again');
    expect(heading()).toBe('Sent. No USB, no post office.');
  });

  it('says to everybody else that the link has ended', async () => {
    answers[OPEN] = () => shown({ state: 'ENDED' });
    await visit(`/upload#${TOKEN}`);
    expect(heading()).toBe("This link doesn't work any more");
    expect(bodies(RELEASED).length).toBeGreaterThan(0);
  });

  it.each(['LOCKED', 'STOPPED', 'ON_HOLD'])(
    'is not asked about a link that is %s',
    async (state) => {
      answers[OPEN] = () => shown({ state });
      await visit(`/upload#${TOKEN}`);
      expect(bodies(RELEASED)).toEqual([]);
    },
  );
});
