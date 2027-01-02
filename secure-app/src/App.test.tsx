import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import './i18n';

const FORM = '0190c1a0-0000-7000-8000-00000000000f';
const CODE = 'invented-code_1';
const SAYS = {
  version: 3,
  fingerprint: 'print-one',
  name: 'Zoë Invented',
  born: '3 April 1961',
  intro: 'Red Gum Clinic would like a copy of the records of Zoë Invented.',
  detailsHeading: 'Her details',
  details: [
    { label: 'Name of hers', value: 'Zoë Invented' },
    { label: 'Another name', value: 'Zoë Before' },
  ],
  agreeHeading: 'Who is asked',
  oldPractices: ['Red Gum Clinic asks Harbour Medical.', 'Red Gum Clinic asks Hill Rooms.'],
  knowHeading: 'Good to know',
  know: ['Nobody asks you for money.', 'Please phone (02) 5550 1234.'],
  question: 'Is it right?',
  yes: 'Yes, it is',
  agreement: 'Zoë Invented agrees to all of this.',
  ownSignature: 'That is how I sign',
};
/** As the staff corrected it. */
const CORRECTED = {
  ...(JSON.parse(JSON.stringify(SAYS).replaceAll('Zoë Invented', 'Zoë Corrected')) as typeof SAYS),
  ...{ version: 4, fingerprint: 'print-two' },
};
/** With somebody who helps. */
const HELPED = {
  ...{ ...SAYS, fingerprint: 'print-helped', agreement: 'Zoë agrees, with help.' },
  who: {
    heading: 'Who helps',
    details: [{ label: 'Helper', value: 'Bo Invented' }],
    text: 'Bo Invented is helping Zoë Invented.',
  },
};
/** Somebody else signs, and hasn't said who that is. */
const FOR = { signsFor: { version: 3, name: 'Zoë Invented', born: '3 April 2015' } };
const SIGNED_BY_ADA = {
  ...{ ...SAYS, fingerprint: 'print-ada', born: '3 April 2015', agreement: 'I sign for Zoë.' },
  who: {
    heading: 'Who signs here',
    details: [
      { label: 'Name of the signer', value: 'Ada Invented' },
      { label: 'Phone of the signer', value: '0491 570 156' },
    ],
    text: 'Ada Invented signs for Zoë Invented, as a parent.',
  },
};
const nothing = () => new Response(null, { status: 204 });
const problem = (status: number, code: string) => () =>
  Response.json({ type: 'about:blank', status, code }, { status });
const closed = problem(401, 'not-signed-in');
const unreachable = () => Promise.reject(new TypeError('failed'));
const tooMany = (wait: number) => () =>
  Response.json(
    { type: 'about:blank', status: 429, code: 'too-many-calls' },
    { status: 429, headers: { 'Retry-After': String(wait) } },
  );
const never = () => new Promise<Response>(() => undefined);

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
type Answer = () => Response | Promise<Response>;
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];
/** As the server counts it. */
let endsAt: number;
/** False when the form was open for the longest time. */
let canStay: boolean;
/** Where Staff want it signed, and the time without activity there, in seconds. */
let device: 'TABLET' | 'PHONE' | 'EMAIL';
let idle: number;
const again = () => {
  endsAt = Date.now() + idle * 1000;
};
/** As the server says it: another one for other details, but not for whoever helps or signs. */
const basisOf = (says: object) =>
  `basis of ${'signsFor' in says ? JSON.stringify(says.signsFor) : 'fingerprint' in says ? String(says.fingerprint) : ''}`;
/** What the form says now, or nothing before the right date of birth. */
const now =
  (says?: object, isActivity = false, basis = says && basisOf(says)): Answer =>
  () => {
    // Too late, as the server says it too.
    if (isActivity && Date.now() < endsAt) {
      again();
    }
    const secondsLeft = Math.ceil((endsAt - Date.now()) / 1000);
    return secondsLeft <= 0
      ? closed()
      : Response.json({
          secondsLeft,
          secondsUntilWarning: Math.max(0, secondsLeft - 60),
          canStay,
          basis: basis ?? null,
          ...(says && 'signsFor' in says ? { says: null, ...says } : { says, signsFor: null }),
        });
  };
/** Every answer about the form says this from now on. */
function form(says?: object) {
  answers[LOOK] = now(says);
  answers[STAY] = now(says, true);
}
const opened = (form = FORM) =>
  Response.json({
    ...{ form, device },
    ...{ secondsLeft: idle, secondsUntilWarning: idle - 60, canStay: true },
  });
const OPEN = 'POST forms/open';
const LEAVE = 'POST forms/leave';
const LOOK = `GET forms/${FORM}`;
const STAY = `POST forms/${FORM}/active`;
const DATE = `POST forms/${FORM}/date-of-birth`;
const RETURN = `POST forms/${FORM}/return`;
const WHO = `POST forms/${FORM}/who`;
const SIGN = `POST forms/${FORM}/sign`;
const SIGNED = 'POST forms/signed';
const EMAILED = 'POST forms/from-email';

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const text = () => document.body.textContent;
const alerts = () =>
  screen
    .queryAllByRole('alert')
    .map((place) => place.textContent)
    .join('');
const times = (what: string) => asked.filter((one) => one.what === what).length;
const bodies = (what: string) => asked.filter((one) => one.what === what).map((one) => one.body);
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
/** The Back button brings the whole page back as it was. */
async function comeBack() {
  const event = new Event('pageshow');
  Object.defineProperty(event, 'persisted', { value: true });
  fireEvent(window, event);
  await pass(0);
}
/** Another code in the same page. */
async function scan(code: string) {
  window.history.replaceState(null, '', `/#form=${code}`);
  fireEvent(window, new HashChangeEvent('hashchange'));
  await pass(0);
}
/** The answer comes when the test says so. */
function waiting(what: string) {
  const arrived: ((answer: Response) => void)[] = [];
  answers[what] = () =>
    new Promise((resolve) => {
      arrived.push(resolve);
    });
  return arrived;
}
const field = () => screen.getByLabelText<HTMLInputElement>('Date of birth');
async function give(typed: string) {
  fireEvent.change(field(), { target: { value: typed } });
  await press('Show the form');
}
async function read() {
  await open(`/#form=${CODE}`);
  form(SAYS);
  await give('3/4/1961');
  expect(heading()).toBe('Please read this form');
}
let visibility = 'visible';
async function look(state: 'visible' | 'hidden') {
  visibility = state;
  fireEvent(document, new Event('visibilitychange'));
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  visibility = 'visible';
  vi.spyOn(document, 'visibilityState', 'get').mockImplementation(
    () => visibility as DocumentVisibilityState,
  );
  // Not known to this imitation of a browser.
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true;
    this.querySelector('button')?.focus();
  };
  HTMLDialogElement.prototype.close = function () {
    this.open = false;
  };
  asked = [];
  canStay = true;
  device = 'TABLET';
  idle = 300;
  again();
  answers = {
    'GET status': () => Response.json({ status: 'running' }),
    [LEAVE]: nothing,
    [OPEN]: () => {
      again();
      return opened();
    },
    [DATE]: now(SAYS, true),
    [RETURN]: nothing,
  };
  form();
  server.mockImplementation(async (request) => {
    expect(request.url).toMatch(/^http:\/\/app\.localhost\/api\/visitor\//);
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

describe('a page without a code', () => {
  it.each(['/', '/#upload', '/anything#form'])(
    'at %s shows no form, and ends the one that was open',
    async (address) => {
      await open(address);
      expect(heading()).toBe('Received a request for records?');
      expect(screen.getByRole('status').textContent).toBe('The system is running');
      expect(bodies(LEAVE)).toEqual([{}]);
      expect(times(OPEN)).toBe(0);
    },
  );
});

describe('a code', () => {
  it('opens the form once, and is gone from the address before anything else happens', async () => {
    const before = window.history.length;
    answers[OPEN] = () => {
      expect(window.location.href).not.toContain(CODE);
      return opened();
    };
    await open(`/#form=${CODE}`);
    expect(bodies(OPEN)).toEqual([{ code: CODE }]);
    expect(times(LEAVE)).toBe(0);
    expect(heading()).toBe('First, the date of birth');
    expect(window.location.pathname + window.location.hash).toBe('/');
    expect(window.history.length).toBe(before);
    expect(localStorage).toHaveLength(0);
    expect(sessionStorage).toHaveLength(0);
    expect(document.body.innerHTML).not.toContain(CODE);
  });

  it('that is refused says to ask for a new one', async () => {
    answers[OPEN] = problem(403, 'link-refused');
    await open(`/#form=${CODE}`);
    expect(heading()).toBe("This code doesn't work");
    expect(text()).toContain('ask the staff to show a new code');
    await pass(60_000);
    expect(times(LOOK)).toBe(0);
  });

  it('is not used up by a browser without cookies, which hears what to do', async () => {
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(false);
    await open(`/#form=${CODE}`);
    expect(times(OPEN)).toBe(0);
    expect(heading()).toBe('This browser blocks cookies');
    expect(text()).toContain('allow cookies for this page and then scan the code again');
    expect(window.location.hash).toBe('');
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(true);
    await scan(CODE);
    expect(heading()).toBe('First, the date of birth');
  });

  const waits = async () => {
    await pass(5000);
  };
  const types = () => give('3/4/1961');
  it.each<[string, () => Promise<void>]>([
    ['the page asks', waits],
    ['a date is typed', types],
  ])('whose cookie was not kept says that it can be that, when %s', async (_, ask) => {
    await open(`/#form=${CODE}`);
    [LOOK, STAY, DATE].forEach((what) => (answers[what] = closed));
    await ask();
    expect(heading()).toBe('This form is closed');
    expect(text()).toContain('Either the staff closed it, or this browser blocks cookies');
  });

  it.each<[string, Answer, () => Promise<void>, () => Promise<void>]>([
    ['it was known before', closed, waits, waits],
    ['a wrong date was counted before', closed, () => give('4/4/1961'), types],
    ['another form is open', problem(404, 'not-found'), () => Promise.resolve(), waits],
  ])('that ended says nothing about cookies when %s', async (_, answer, first, then) => {
    answers[DATE] = problem(422, 'birth-date-wrong');
    await open(`/#form=${CODE}`);
    await first();
    [LOOK, STAY, DATE].forEach((what) => (answers[what] = answer));
    await then();
    expect(heading()).toBe('This form is closed');
    expect(text()).not.toContain('cookies');
  });

  it('is kept while the server does not answer', async () => {
    answers[OPEN] = unreachable;
    await open(`/#form=${CODE}`);
    expect(screen.getByRole('status').textContent).toMatch(/^There is a problem/);
    answers[OPEN] = () => opened();
    await press('Try again');
    expect(heading()).toBe('First, the date of birth');
    expect(bodies(OPEN)).toEqual([{ code: CODE }, { code: CODE }]);
  });

  it('that comes into the same page replaces the form that is open', async () => {
    await read();
    let late: (answer: Response) => void = () => undefined;
    answers[LOOK] = () =>
      new Promise((resolve) => {
        late = resolve;
      });
    await pass(5000);
    form();
    window.history.replaceState(null, '', '/#form=another');
    fireEvent(window, new HashChangeEvent('hashchange'));
    await pass(0);
    expect(bodies(OPEN).at(-1)).toEqual({ code: 'another' });
    expect(window.location.hash).toBe('');
    late(await now(SAYS)());
    await pass(0);
    expect(heading()).toBe('First, the date of birth');
    expect(text()).not.toContain('Zoë');
  });
});

describe('two codes, one soon after the other', () => {
  it('are opened one after the other, and only the last one counts', async () => {
    const arrived = waiting(OPEN);
    await open(`/#form=${CODE}`);
    await scan('second');
    await scan('third');
    expect(bodies(OPEN)).toEqual([{ code: CODE }]);
    arrived[0]?.(opened('0190c1a0-0000-7000-8000-000000000001'));
    await pass(0);
    expect(bodies(OPEN)).toEqual([{ code: CODE }, { code: 'third' }]);
    expect(heading()).toBe('Opening the form');
    arrived[1]?.(opened());
    await pass(5000);
    expect(heading()).toBe('First, the date of birth');
    expect(times(LOOK)).toBe(1);
    expect(times(LEAVE)).toBe(0);
  });

  it('leave nothing open when nobody waits for the answer any more', async () => {
    const arrived = waiting(OPEN);
    await open(`/#form=${CODE}`);
    await comeBack();
    arrived[0]?.(opened());
    await pass(0);
    expect(heading()).toBe('Received a request for records?');
    expect(bodies(LEAVE).at(-1)).toEqual({ form: FORM });
  });
});

describe('the date of birth', () => {
  beforeEach(() => open(`/#form=${CODE}`));

  it('opens the form as it was typed', async () => {
    expect(document.activeElement?.textContent).toBe('First, the date of birth');
    expect(field().autocomplete).toBe('off');
    form(SAYS);
    await give('3 4 61');
    expect(bodies(DATE)).toEqual([{ dateOfBirth: '3 4 61' }]);
    expect(heading()).toBe('Please read this form');
    expect(document.activeElement?.textContent).toBe('Please read this form');
  });

  it.each<[string, Answer, RegExp]>([
    ['is another one', problem(422, 'birth-date-wrong'), /ask the staff to check what they typed/],
    ['is no date', problem(422, 'not-a-date'), /type the day, month and year/],
    ['got no answer', unreachable, /couldn't check it/],
  ])('says so when it %s, and keeps it', async (_, answer, words) => {
    answers[DATE] = answer;
    await give('4/4/1961');
    expect(alerts()).toMatch(words);
    expect(field().value).toBe('4/4/1961');
    expect(document.activeElement).toBe(field());
    answers[DATE] = now(SAYS, true);
    form(SAYS);
    await give('3/4/1961');
    expect(heading()).toBe('Please read this form');
  });

  it('locks the form after too many wrong ones', async () => {
    answers[DATE] = problem(409, 'form-locked');
    await give('4/4/1961');
    expect(heading()).toBe('Too many tries');
    expect(screen.queryByRole('textbox')).toBeNull();
    const before = asked.length;
    await pass(60_000);
    expect(asked).toHaveLength(before);
  });

  it.each<[string, Answer]>([
    ['is no date', problem(422, 'not-a-date')],
    ['got no answer', unreachable],
  ])('is a sign of somebody also when it %s', async (_, answer) => {
    answers[DATE] = answer;
    // Not the typing itself, which the server hears of by the way.
    await pass(20_000);
    fireEvent.submit(field());
    await pass(0);
    expect(times(DATE)).toBe(1);
    expect(times(STAY)).toBe(0);
    await pass(5000);
    expect(times(STAY)).toBe(1);
  });

  it('is sent once, however often it is pressed', async () => {
    answers[DATE] = never;
    await give('3/4/1961');
    fireEvent.submit(field());
    await pass(0);
    expect(times(DATE)).toBe(1);
    expect(times(LOOK)).toBe(0);
  });
});

describe('the form', () => {
  it('shows every word that the server signs, and in its order', async () => {
    await read();
    const said = [
      ...[SAYS.intro, SAYS.detailsHeading, 'Name of hers', 'Zoë Invented', 'Another name'],
      ...['Zoë Before', SAYS.agreeHeading, ...SAYS.oldPractices, SAYS.knowHeading, ...SAYS.know],
    ].join('');
    expect(text()).toContain(said);
    // The rest of the page is only what can be pressed, and what to do for whoever won't sign.
    expect(document.querySelector('section')?.textContent).toBe(
      `Please read this form${said}Someone is helping meIf you don't want to sign, please give the tablet back to the staff.Go on to signSomething isn't right`,
    );
    expect(screen.queryByRole('link')).toBeNull();
    expect(document.title).not.toMatch(/Zo/);
  });

  it('has each paragraph of its own', async () => {
    await read();
    for (const paragraph of [SAYS.intro, ...SAYS.oldPractices, ...SAYS.know]) {
      expect(screen.getByText(paragraph).tagName).toBe('P');
    }
    expect(screen.getByRole('region', { name: SAYS.knowHeading }).textContent).not.toMatch(
      /Harbour|Hill/,
    );
  });

  it('says when Staff changed something, and nothing about a new appointment', async () => {
    await read();
    form({ ...SAYS, version: 4 });
    await pass(5000);
    expect(alerts()).toBe('');
    form({ ...CORRECTED, version: 5 });
    await pass(5000);
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
    expect(text()).toContain('Zoë Corrected');
    expect(text()).not.toContain('Zoë Invented');
  });

  it('asks for the date of birth again when Staff changed it', async () => {
    await read();
    form();
    await pass(5000);
    expect(heading()).toBe('First, the date of birth');
    expect(alerts()).toMatch(/changed something on the form/);
    expect(text()).not.toContain('Zoë');
    expect(field().value).toBe('');
  });
});

describe('a change by Staff', () => {
  it('is said also when the page could not ask for a while', async () => {
    await read();
    answers[LOOK] = unreachable;
    answers[STAY] = unreachable;
    await pass(300_000);
    expect(heading()).toBe('One moment');
    again();
    form(CORRECTED);
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
  });

  it('is said also when the page was covered', async () => {
    await read();
    await look('hidden');
    form(CORRECTED);
    await pass(5000);
    await look('visible');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
  });

  it('leads from the question what is wrong back to the date of birth and the form', async () => {
    await read();
    await press("Something isn't right");
    form();
    await pass(5000);
    expect(heading()).toBe('First, the date of birth');
    form(SAYS);
    await give('3/4/1961');
    expect(heading()).toBe('Please read this form');
  });
});

describe('something that is not right', () => {
  it('closes the form unsigned', async () => {
    await read();
    await press("Something isn't right");
    expect(heading()).toBe("What isn't right?");
    await press('Close the form and tell the staff');
    expect(alerts()).toBe("Please choose what isn't right.");
    expect(times(RETURN)).toBe(0);

    fireEvent.click(screen.getByLabelText('The date of birth'));
    expect(alerts()).toBe('');
    await press('Close the form and tell the staff');
    expect(bodies(RETURN)).toEqual([{ version: 3, problem: 'DATE_OF_BIRTH' }]);
    expect(heading()).toBe('Thank you');
    expect(text()).not.toContain('Zoë');
  });

  it('can still be nothing', async () => {
    await read();
    await press("Something isn't right");
    await press('Go back to the form');
    expect(heading()).toBe('Please read this form');
    expect(times(RETURN)).toBe(0);
  });

  it('is sent again when only something changed that is not on the form', async () => {
    await read();
    form({ ...SAYS, version: 4 });
    answers[RETURN] = () => {
      answers[RETURN] = nothing;
      return problem(409, 'pack-changed')();
    };
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(bodies(RETURN).at(-1)).toEqual({ version: 4, problem: 'NAME' });
    expect(heading()).toBe('Thank you');
  });

  it('is asked again when the form changed', async () => {
    await read();
    form(CORRECTED);
    answers[RETURN] = problem(409, 'pack-changed');
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(times(RETURN)).toBe(1);
    expect(heading()).toBe("What isn't right?");
    expect(alerts()).toMatch(/go back and read it again/);
    await press('Go back to the form');
    expect(text()).toContain('Zoë Corrected');
  });

  it('is about what was read, and not about what the page has heard since then', async () => {
    await read();
    await press("Something isn't right");
    form(CORRECTED);
    await pass(5000);
    expect(alerts()).toMatch(/go back and read it again/);
    answers[RETURN] = problem(409, 'pack-changed');
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(bodies(RETURN)).toEqual([{ version: 3, problem: 'NAME' }]);
    expect(heading()).toBe("What isn't right?");
    expect(document.activeElement?.textContent).toMatch(/go back and read it again/);
  });

  it('leads at once to the date of birth when that is asked for again', async () => {
    await read();
    await press("Something isn't right");
    form();
    answers[RETURN] = problem(403, 'not-allowed');
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(heading()).toBe('First, the date of birth');
    expect(alerts()).toMatch(/type the date of birth again/);
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('begins anew after going back to the form', async () => {
    await read();
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    answers[RETURN] = unreachable;
    await press('Close the form and tell the staff');
    expect(alerts()).toMatch(/couldn't tell the staff/);
    await press('Go back to the form');
    await press("Something isn't right");
    expect(alerts()).toBe('');
  });

  it('keeps the choice when the server does not answer', async () => {
    await read();
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('Something else'));
    answers[RETURN] = unreachable;
    await press('Close the form and tell the staff');
    expect(alerts()).toMatch(/couldn't tell the staff/);
    expect(screen.getByLabelText<HTMLInputElement>('Something else').checked).toBe(true);
  });
});

describe('the signature', () => {
  const UNKNOWN = 'This form is closed';
  /** Somebody pressed "Sign", so only the staff can know. */
  function expectUnknown() {
    expect(heading()).toBe(UNKNOWN);
    expect(text()).toMatch(/can't say here whether it is signed.*ask the staff/);
    expect(text()).not.toContain('Nothing was signed');
  }
  const missing =
    (...wrong: string[]) =>
    () =>
      Response.json(
        { type: 'about:blank', status: 422, code: 'signature-wrong', wrong },
        { status: 422 },
      );
  const typed = () =>
    screen.getByLabelText<HTMLInputElement>('Your full name, as it is on this form');
  const tick = () => screen.getByLabelText<HTMLInputElement>(SAYS.ownSignature);
  const pad = () => screen.getByRole('img');
  const drawn = () => pad().querySelector('path')?.getAttribute('d');

  async function toSign() {
    await read();
    await press('Go on to sign');
    await press(SAYS.yes);
    expect(heading()).toBe('Your signature');
  }
  function draw() {
    // Not known to this imitation of a browser.
    pad().setPointerCapture = () => undefined;
    pad().getBoundingClientRect = () => new DOMRect(0, 0, 500, 200);
    const pen = { pointerId: 1, button: 0 };
    fireEvent.pointerDown(pad(), { ...pen, clientX: 50, clientY: 50 });
    fireEvent.pointerMove(pad(), { ...pen, clientX: 200, clientY: 100 });
    // The hand rests on the glass.
    fireEvent.pointerDown(pad(), { ...pen, pointerId: 2, clientX: 400, clientY: 190 });
    fireEvent.pointerMove(pad(), { ...pen, pointerId: 2, clientX: 410, clientY: 190 });
    fireEvent.pointerUp(pad(), pen);
    fireEvent.pointerMove(pad(), { ...pen, clientX: 300, clientY: 100 });
  }
  function type() {
    fireEvent.click(screen.getByLabelText('Type my name'));
    fireEvent.change(typed(), { target: { value: 'Zoë Invented' } });
    fireEvent.click(tick());
  }

  it('comes after a yes to the name and the date of birth', async () => {
    await read();
    await press('Go on to sign');
    expect(heading()).toBe(SAYS.question);
    expect(document.activeElement?.textContent).toBe(SAYS.question);
    expect(screen.getByText('Zoë Invented').parentElement?.className).toContain('text-3xl');
    expect(text()).toContain('3 April 1961');
    await press('Go back to the form');
    expect(heading()).toBe('Please read this form');
    await press('Go on to sign');
    await press("No, something isn't right");
    expect(heading()).toBe("What isn't right?");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(bodies(RETURN)).toEqual([{ version: 3, problem: 'NAME' }]);
    expect(times(SIGN)).toBe(0);
  });

  it('can be drawn', async () => {
    answers[SIGN] = nothing;
    await toSign();
    expect(text()).toContain(SAYS.agreement);
    expect(pad().getAttribute('aria-label')).toBe('The box is empty');
    draw();
    expect(pad().getAttribute('aria-label')).toBe('There is a drawing in the box');
    expect(drawn()).toBe('M100 100L400 200');
    await press('Clear the box');
    expect(drawn()).toBe('');
    draw();
    await press('Sign');
    expect(bodies(SIGN)).toEqual([
      {
        ...{ fingerprint: 'print-one', confirmed: true, method: 'DRAWN' },
        strokes: [[100, 100, 400, 200]],
      },
    ]);
    expect(heading()).toBe('Thank you. Please return the tablet.');
    expect(document.body.innerHTML).not.toContain('Zoë');
    const before = asked.length;
    await pass(60_000);
    expect(asked).toHaveLength(before);
  });

  it('can be typed', async () => {
    answers[SIGN] = nothing;
    await toSign();
    type();
    expect(typed().autocomplete).toBe('off');
    await press('Sign');
    expect(bodies(SIGN)).toEqual([
      {
        ...{ fingerprint: 'print-one', confirmed: true, method: 'TYPED' },
        ...{ typedName: 'Zoë Invented', ticked: true },
      },
    ]);
    expect(heading()).toBe('Thank you. Please return the tablet.');
  });

  it('says everything that is missing at once, and keeps the rest', async () => {
    answers[SIGN] = missing('OTHER_NAME', 'NOT_TICKED');
    await toSign();
    fireEvent.click(screen.getByLabelText('Type my name'));
    fireEvent.change(typed(), { target: { value: 'Zoë' } });
    await press('Sign');
    expect(alerts()).toMatch(/isn't the name on the form.*tick the box/);
    expect(document.activeElement?.getAttribute('role')).toBe('alert');
    expect(typed().value).toBe('Zoë');
    expect(typed().getAttribute('aria-invalid')).toBe('true');
    expect(tick().getAttribute('aria-invalid')).toBe('true');
    // Nobody is asked for what the other way needs.
    fireEvent.click(screen.getByLabelText('Draw my signature'));
    expect(alerts()).toBe('');
    answers[SIGN] = missing('NOT_DRAWN');
    await press('Sign');
    expect(alerts()).toBe('Please draw your signature in the box.');
  });

  it('is sent once, however often it is pressed', async () => {
    answers[SIGN] = never;
    await toSign();
    type();
    await press('Sign');
    fireEvent.submit(typed());
    await pass(0);
    expect(times(SIGN)).toBe(1);
  });

  it('says that nothing is signed when it could not be saved, and keeps the drawing', async () => {
    answers[SIGN] = problem(503, 'temporarily-unavailable');
    await toSign();
    draw();
    await press('Sign');
    expect(alerts()).toMatch(/isn't signed yet/);
    expect(drawn()).toBe('M100 100L400 200');
    answers[SIGN] = nothing;
    await press('Sign');
    expect(heading()).toBe('Thank you. Please return the tablet.');
  });

  it('is not saved when this address calls too often, and can be sent again', async () => {
    answers[SIGN] = tooMany(45);
    await toSign();
    draw();
    await press('Sign');
    expect(alerts()).toMatch(/isn't signed yet/);
    answers[SIGN] = nothing;
    await press('Sign');
    expect(heading()).toBe('Thank you. Please return the tablet.');
  });

  it('says so when it could not be saved too often', async () => {
    answers[SIGN] = problem(429, 'too-many-tries');
    await toSign();
    draw();
    await press('Sign');
    expect(alerts()).toMatch(/give the tablet back to the staff/);
  });

  it('never says that nothing is signed while nobody knows', async () => {
    answers[SIGN] = problem(503, 'database-unavailable');
    await toSign();
    draw();
    await press('Sign');
    expect(alerts()).toMatch(/don't know yet whether the form was signed/);
    // This one surely signed nothing, but the one before still may have.
    answers[SIGN] = problem(503, 'temporarily-unavailable');
    await press('Sign');
    expect(alerts()).toMatch(/don't know yet whether the form was signed/);
  });

  it.each([
    [true, 'Thank you. Please return the tablet.'],
    [false, UNKNOWN],
  ])('asks after a lost answer whether it was signed (%s)', async (signed, title) => {
    answers[SIGN] = unreachable;
    await toSign();
    draw();
    await press('Sign');
    answers[LOOK] = closed;
    answers[STAY] = closed;
    answers[SIGNED] = unreachable;
    await pass(5000);
    expect(heading()).toBe('One moment');
    expect(text()).toContain('whether the form was signed');
    expect(screen.getByRole('status').textContent).toMatch(/^There is a problem/);
    expect(document.body.innerHTML).not.toContain('Zoë');
    answers[SIGNED] = () => Response.json({ signed });
    await pass(5000);
    expect(heading()).toBe(title);
    if (!signed) {
      expectUnknown();
    }
    expect(bodies(SIGNED).at(-1)).toEqual({ form: FORM });
    const before = asked.length;
    await pass(60_000);
    expect(asked).toHaveLength(before);
  });

  it('that is pressed again after it had worked is still signed', async () => {
    answers[SIGN] = unreachable;
    await toSign();
    draw();
    await press('Sign');
    answers[SIGN] = closed;
    answers[SIGNED] = () => Response.json({ signed: true });
    await press('Sign');
    expect(heading()).toBe('Thank you. Please return the tablet.');
  });

  it('that comes after the time is over never says that nothing is signed', async () => {
    await toSign();
    draw();
    const arrived = waiting(SIGN);
    await pass(285_000);
    await press('Sign');
    await pass(25_000);
    expect(heading()).toBe('One moment');
    answers[SIGNED] = () => Response.json({ signed: false });
    arrived[0]?.(closed());
    await pass(0);
    expectUnknown();
  });

  it('of a practice that stops meanwhile first closes the form, and then says how it is', async () => {
    answers[SIGN] = unreachable;
    await toSign();
    draw();
    await press('Sign');
    answers[LOOK] = problem(403, 'practice-suspended');
    answers[STAY] = answers[LOOK];
    answers[SIGNED] = () => Response.json({ signed: false });
    await pass(5000);
    expectUnknown();
    expect(asked.slice(-2).map(({ what }) => what)).toEqual([LEAVE, SIGNED]);
  });

  it('is asked for only once the form is surely closed', async () => {
    answers[SIGN] = unreachable;
    await toSign();
    draw();
    await press('Sign');
    answers[LOOK] = closed;
    answers[STAY] = closed;
    answers[LEAVE] = problem(503, 'database-unavailable');
    const before = times(LEAVE);
    await pass(5000);
    expect(heading()).toBe('One moment');
    expect(times(LEAVE)).toBe(before + 1);
    await pass(5000);
    expect(times(LEAVE)).toBe(before + 2);
    // Until then, it could still be signed.
    expect(times(SIGNED)).toBe(0);
    expect(heading()).toBe('One moment');
    answers[LEAVE] = nothing;
    answers[SIGNED] = () => Response.json({ signed: true });
    await pass(5000);
    expect(heading()).toBe('Thank you. Please return the tablet.');
  });

  const visible = () => screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent);

  it.each<[string, Answer, RegExp]>([
    ['is not saved', problem(503, 'temporarily-unavailable'), /isn't signed yet/],
    ['has something missing', missing('NOT_DRAWN'), /Please draw your signature/],
    ['is lost', unreachable, /don't know yet whether the form was signed/],
  ])('keeps the drawing and says so when the time ends and it %s', async (_, answer, says) => {
    await toSign();
    draw();
    await pass(285_000);
    const arrived = waiting(SIGN);
    await press('Sign');
    // The server gives more time, but this device doesn't know that yet.
    again();
    await pass(25_000);
    expect(visible()).toEqual(['One moment']);
    const looks = waiting(LOOK);
    const stays = waiting(STAY);
    const response = await Promise.resolve(answer()).catch(() => undefined);
    arrived[0]?.(response ?? Response.error());
    await pass(3000);
    // Nobody sees anything of it before the server has said that the form is still open.
    expect(visible()).toEqual(['One moment']);
    form(SAYS);
    for (const look of [...looks, ...stays]) {
      look(await now(SAYS)());
    }
    await pass(0);
    expect(visible()).toEqual(['Your signature']);
    expect(alerts()).toMatch(says);
    expect(drawn()).toBe('M100 100L400 200');
  });

  it('whose answer comes late changes nothing in the next form', async () => {
    await toSign();
    draw();
    const arrived = waiting(SIGN);
    await press('Sign');
    form();
    await scan('second');
    form(SAYS);
    await give('3/4/1961');
    await press('Go on to sign');
    await press(SAYS.yes);
    draw();
    answers[SIGN] = unreachable;
    await press('Sign');
    expect(alerts()).toMatch(/don't know yet whether the form was signed/);
    // The one of the form before.
    arrived[0]?.(problem(503, 'temporarily-unavailable')());
    await pass(0);
    answers[SIGN] = problem(503, 'temporarily-unavailable');
    await press('Sign');
    expect(alerts()).toMatch(/don't know yet whether the form was signed/);
  });

  it('shows its answer at once to whoever comes back to the page meanwhile', async () => {
    await toSign();
    draw();
    const arrived = waiting(SIGN);
    await press('Sign');
    await look('hidden');
    await look('visible');
    expect(visible()).toEqual(['One moment']);
    arrived[0]?.(problem(503, 'temporarily-unavailable')());
    await pass(0);
    expect(visible()).toEqual(['Your signature']);
    expect(alerts()).toMatch(/isn't signed yet/);
    expect(drawn()).toBe('M100 100L400 200');
  });

  it('leads to the date of birth when that must be given again', async () => {
    await toSign();
    draw();
    form();
    answers[SIGN] = problem(403, 'not-allowed');
    await press('Sign');
    expect(heading()).toBe('First, the date of birth');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it.each<[string, Answer, Answer]>([
    ['the form changed and cannot be read again', problem(409, 'pack-changed'), unreachable],
    ['the server does not accept it', problem(400, 'bad-request'), now(SAYS, true)],
  ])('says that nothing is signed yet when %s', async (_, answer, reread) => {
    await toSign();
    draw();
    answers[SIGN] = answer;
    answers[STAY] = reread;
    await press('Sign');
    expect(heading()).toBe('Your signature');
    expect(alerts()).toMatch(/isn't signed yet/);
    expect(drawn()).toBe('M100 100L400 200');
  });

  it('draws nothing more once there is far more than any signature', async () => {
    await toSign();
    draw();
    const pen = { pointerId: 1, button: 0 };
    for (let count = 1; count < 200; count++) {
      fireEvent.pointerDown(pad(), { ...pen, clientX: count, clientY: 10 });
      fireEvent.pointerUp(pad(), pen);
    }
    const most = drawn();
    expect(most?.match(/M/g)).toHaveLength(200);
    fireEvent.pointerDown(pad(), { ...pen, clientX: 300, clientY: 150 });
    fireEvent.pointerMove(pad(), { ...pen, clientX: 400, clientY: 180 });
    expect(drawn()).toBe(most);
    fireEvent.pointerUp(pad(), pen);
    await press('Clear the box');
    draw();
    expect(drawn()).toBe('M100 100L400 200');
  });

  it('draws nothing more after as many points as the server takes', async () => {
    await toSign();
    pad().setPointerCapture = () => undefined;
    pad().getBoundingClientRect = () => new DOMRect(0, 0, 500, 200);
    const pen = { pointerId: 1, button: 0 };
    fireEvent.pointerDown(pad(), { ...pen, clientX: 0, clientY: 0 });
    // Many at once, because each one is drawn anew.
    act(() => {
      for (let count = 1; count < 5000; count++) {
        fireEvent.pointerMove(pad(), { ...pen, clientX: count % 2 ? 500 : 0, clientY: 0 });
      }
    });
    const most = drawn();
    expect(most?.match(/\d+ \d+/g)).toHaveLength(5000);
    fireEvent.pointerMove(pad(), { ...pen, clientX: 100, clientY: 100 });
    fireEvent.pointerUp(pad(), pen);
    fireEvent.pointerDown(pad(), { ...pen, clientX: 300, clientY: 150 });
    fireEvent.pointerMove(pad(), { ...pen, clientX: 400, clientY: 180 });
    expect(drawn()).toBe(most);
  });

  it('is for the words that were read, so a change by Staff leads back to them', async () => {
    await toSign();
    draw();
    form(CORRECTED);
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
    await press('Go on to sign');
    expect(text()).toContain('Zoë Corrected');
    await press(SAYS.yes);
    // Whoever signs now has read something else.
    expect(drawn()).toBe('');
    answers[SIGN] = nothing;
    draw();
    await press('Sign');
    expect(bodies(SIGN)).toMatchObject([{ fingerprint: 'print-two' }]);
  });

  it('is not accepted for other words, which are then shown', async () => {
    await toSign();
    draw();
    form(CORRECTED);
    answers[SIGN] = problem(409, 'pack-changed');
    await press('Sign');
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(times(SIGN)).toBe(1);
  });

  it('does not take the drawing of whoever comes with the next code', async () => {
    await toSign();
    draw();
    form();
    await scan('second');
    form(SAYS);
    await give('3/4/1961');
    await press('Go on to sign');
    await press(SAYS.yes);
    expect(drawn()).toBe('');
  });
});

const type = (label: string, value: string) => {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
};
const typed = (label: string) => screen.getByLabelText<HTMLInputElement>(label).value;
const wrong =
  (...these: string[]): Answer =>
  () =>
    Response.json(
      { type: 'about:blank', status: 422, code: 'signer-wrong', wrong: these },
      { status: 422 },
    );
const signs = async (name: string) => {
  fireEvent.click(screen.getByLabelText('Type my name'));
  type('Your full name, as it is on this form', name);
  fireEvent.click(screen.getByLabelText(SAYS.ownSignature));
  await press('Sign');
};

/** Every answer says this from now on, with the basis of what was there before. */
const sameBasis = (says: object, before: object) => {
  answers[LOOK] = now(says, false, basisOf(before));
  answers[STAY] = now(says, true, basisOf(before));
};

describe('somebody who helps', () => {
  const TICK = 'Someone is helping me';
  const NAME = 'The full name of the person who helps you';
  const PUT = 'Put this name on the form';
  const tick = () => {
    fireEvent.click(screen.getByLabelText(TICK));
  };
  async function helped() {
    await read();
    tick();
    type(NAME, 'Bo Invented');
    answers[WHO] = now(HELPED, true, basisOf(SAYS));
    await press(PUT);
  }

  it('is on the form before the patient signs it', async () => {
    await helped();
    expect(bodies(WHO)).toEqual([{ helper: 'Bo Invented' }]);
    expect(heading()).toBe('Please read this form');
    expect(document.activeElement?.textContent).toBe(
      'The form now says who is helping you. Please read it again.',
    );
    expect(screen.getByRole('region', { name: 'Who helps' }).textContent).toBe(
      'Who helpsHelperBo InventedBo Invented is helping Zoë Invented.',
    );
    // The page asks what is new, and the server doesn't know what was typed.
    await pass(20_000);
    expect(text()).toContain('Bo Invented is helping Zoë Invented.');
    await press('Go on to sign');
    expect(text()).toContain('Bo Invented is helping Zoë Invented.');
    await press(SAYS.yes);
    expect(text()).toContain('Zoë agrees, with help.');
    answers[SIGN] = nothing;
    await signs('Zoë Invented');
    expect(bodies(SIGN)).toMatchObject([{ fingerprint: 'print-helped', helper: 'Bo Invented' }]);
  });

  it.each([
    ['HELPER_MISSING', 'Please type the full name of the person who helps you'],
    ['HELPER_TOO_LONG', 'This name is too long.'],
    ['HELPER_LIKE_NUMBER', 'Please take out the number, and type only the name.'],
    ['HELPER_OTHER_SIGNS', 'without any of these signs: @ : ; ! ? /'],
  ])('must have a name: %s', async (why, words) => {
    await read();
    tick();
    answers[WHO] = wrong(why);
    await press(PUT);
    expect(bodies(WHO)).toEqual([{ helper: '' }]);
    expect(alerts()).toContain(words);
    expect(document.activeElement).toBe(screen.getByLabelText(NAME));
    expect(screen.queryByRole('button', { name: 'Go on to sign' })).toBeNull();
    // Nobody helps after all.
    tick();
    await press('Go on to sign');
    expect(heading()).toBe(SAYS.question);
  });

  const NEWS = 'The form now says who is helping you. Please read it again.';

  it('is said once, and not again to whoever comes back', async () => {
    await helped();
    expect(alerts()).toBe(NEWS);
    await press('Go on to sign');
    await press('Go back to the form');
    expect(text()).toContain('Bo Invented is helping');
    expect(alerts()).toBe('');
    expect(document.activeElement?.textContent).toBe('Please read this form');
    await press('Go on to sign');
    await press(SAYS.yes);
    await press('Go back to the form');
    expect(alerts()).toBe('');
  });

  it('takes no focus from whoever types the same name again', async () => {
    await helped();
    const field = screen.getByLabelText(NAME);
    field.focus();
    type(NAME, 'Bo Invente');
    type(NAME, 'Bo Invented');
    expect(text()).toContain('Bo Invented is helping');
    expect(alerts()).toBe('');
    expect(document.activeElement).toBe(field);
  });

  it('is still on what is signed after the clock jumped', async () => {
    await helped();
    const real = endsAt;
    vi.setSystemTime(Date.now() + 400_000);
    endsAt = real + 400_000;
    await pass(1000);
    expect(heading()).toBe('Please read this form');
    expect(typed(NAME)).toBe('Bo Invented');
    expect(text()).toContain('Bo Invented is helping Zoë Invented.');
    await press('Go on to sign');
    await press(SAYS.yes);
    answers[SIGN] = nothing;
    await signs('Zoë Invented');
    expect(bodies(SIGN)).toMatchObject([{ fingerprint: 'print-helped', helper: 'Bo Invented' }]);
  });

  /** The server doesn't count who signs as a part of the basis. */
  it('is gone when somebody else must sign after all, also from the signature', async () => {
    await helped();
    await press('Go on to sign');
    await press(SAYS.yes);
    expect(heading()).toBe('Your signature');
    sameBasis(FOR, SAYS);
    await pass(5000);
    expect(heading()).toBe('Who signs this form?');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
    expect(text()).not.toContain('Bo Invented');
  });

  it('is asked for again after another name, and is gone without the tick', async () => {
    await helped();
    type(NAME, 'Bo Other');
    expect(text()).not.toContain('Bo Invented is helping');
    expect(screen.getByRole('button', { name: PUT })).toBeTruthy();
    tick();
    await press('Go on to sign');
    await press(SAYS.yes);
    answers[SIGN] = nothing;
    await signs('Zoë Invented');
    expect(bodies(SIGN)[0]).toMatchObject({ fingerprint: 'print-one' });
    expect(bodies(SIGN)[0]).not.toHaveProperty('helper');
  });

  it('stays typed after a change by Staff, but must be on the new form', async () => {
    await helped();
    await press('Go on to sign');
    form(CORRECTED);
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(text()).not.toContain('Bo Invented is helping');
    expect(typed(NAME)).toBe('Bo Invented');
    expect(screen.queryByRole('button', { name: 'Go on to sign' })).toBeNull();
  });

  it('stays typed when the answer was lost', async () => {
    await read();
    tick();
    type(NAME, 'Bo Invented');
    answers[WHO] = unreachable;
    await press(PUT);
    expect(alerts()).toBe("We couldn't send it. Please try again.");
    expect(typed(NAME)).toBe('Bo Invented');
  });
});

describe('somebody else who signs', () => {
  const NAME = 'Your full name';
  const PHONE = 'Your phone number';
  const EMAIL = 'Your email address';
  const TITLE = 'Who signs this form?';
  const ADA = { name: 'Ada Invented', phone: '0491 570 156', email: '' };

  async function toWho() {
    await open(`/#form=${CODE}`);
    form(FOR);
    answers[DATE] = now(FOR, true);
    await give('3/4/2015');
    expect(heading()).toBe(TITLE);
  }
  function fillIn() {
    type(NAME, ADA.name);
    type(PHONE, ADA.phone);
    fireEvent.click(screen.getByLabelText('A parent'));
  }
  async function toRead() {
    await toWho();
    fillIn();
    answers[WHO] = now({ ...FOR, says: SIGNED_BY_ADA }, true, basisOf(FOR));
    await press('Show the form');
    expect(heading()).toBe('Please read this form');
  }

  it.each(['TABLET', 'PHONE'] as const)(
    'says who that is, reads the form and signs in the own name: %s',
    async (where) => {
      device = where;
      await toWho();
      expect(text()).toContain('medical records of Zoë Invented, born 3 April 2015');
      expect(screen.queryByRole('button', { name: 'Go on to sign' })).toBeNull();
      fillIn();
      answers[WHO] = now({ ...FOR, says: SIGNED_BY_ADA }, true, basisOf(FOR));
      await press('Show the form');
      expect(bodies(WHO)).toEqual([{ signer: { ...ADA, authority: 'PARENT' } }]);
      expect(heading()).toBe('Please read this form');
      expect(document.activeElement?.textContent).toBe('Please read this form');
      expect(text()).toContain('Ada Invented signs for Zoë Invented, as a parent.');
      // Only a patient has somebody who helps.
      expect(screen.queryByLabelText('Someone is helping me')).toBeNull();
      await pass(20_000);
      await press('Go on to sign');
      expect(text()).toContain('Ada Invented signs for Zoë Invented, as a parent.');
      await press(SAYS.yes);
      expect(text()).toContain('I sign for Zoë.');
      answers[SIGN] = nothing;
      await signs('Ada Invented');
      expect(bodies(SIGN)).toMatchObject([
        { fingerprint: 'print-ada', signer: { ...ADA, authority: 'PARENT' } },
      ]);
      expect(document.body.innerHTML).not.toMatch(/Ada|Zoë/);
    },
  );

  it('can be something else, in words that are only sent for that', async () => {
    await toWho();
    fillIn();
    expect(screen.queryByLabelText('What should the form say you are?')).toBeNull();
    fireEvent.click(screen.getByLabelText('Someone else who may sign'));
    type('What should the form say you are?', 'Aunt');
    answers[WHO] = wrong('AUTHORITY_WORDS_TOO_LONG');
    await press('Show the form');
    expect(bodies(WHO)[0]).toEqual({ signer: { ...ADA, authority: 'OTHER', words: 'Aunt' } });
    expect(alerts()).toContain('This is too long.');
    fireEvent.click(screen.getByLabelText('A guardian'));
    await press('Show the form');
    expect(bodies(WHO)[1]).toEqual({ signer: { ...ADA, authority: 'GUARDIAN' } });
  });

  it('hears everything that is wrong at once, and begins at the first of it', async () => {
    await toWho();
    answers[WHO] = wrong('NAME_MISSING', 'EMAIL_WRONG', 'CONTACT_MISSING', 'AUTHORITY_MISSING');
    await press('Show the form');
    expect(bodies(WHO)).toEqual([{ signer: { name: '', phone: '', email: '' } }]);
    for (const words of [
      'Please type your full name.',
      'Please type a phone number or an email address.',
      "This isn't a complete email address.",
      'Please choose as what you sign.',
    ]) {
      expect(alerts()).toContain(words);
    }
    expect(document.activeElement).toBe(screen.getByLabelText(NAME));
    answers[WHO] = wrong('PHONE_WRONG');
    await press('Show the form');
    expect(document.activeElement).toBe(screen.getByLabelText(PHONE));
  });

  it('must give a phone number or an email address, which is said once for both', async () => {
    await toWho();
    const says = (label: string) =>
      (screen.getByLabelText(label).getAttribute('aria-describedby') ?? '')
        .split(' ')
        .map((id) => document.getElementById(id)?.textContent)
        .join('');
    const hint =
      'Please fill in a phone number, an email address, or both. Messages about these records go to you.';
    const missing = 'Please type a phone number or an email address.';
    const isWrong = (label: string) => screen.getByLabelText(label).getAttribute('aria-invalid');
    expect([says(PHONE), says(EMAIL)]).toEqual([hint, hint]);
    answers[WHO] = wrong('CONTACT_MISSING');
    await press('Show the form');
    expect([says(PHONE), says(EMAIL)]).toEqual([hint + missing, hint + missing]);
    expect([isWrong(PHONE), isWrong(EMAIL), isWrong(NAME)]).toEqual(['true', 'true', 'false']);
    expect(alerts()).toBe(missing);
    expect(document.activeElement).toBe(screen.getByLabelText(PHONE));
    answers[WHO] = wrong('EMAIL_WRONG');
    await press('Show the form');
    expect([isWrong(PHONE), isWrong(EMAIL)]).toEqual(['false', 'true']);
  });

  it.each([
    ['NAME_LIKE_NUMBER', NAME, 'Please take out the number, and type only your name.'],
    ['NAME_OTHER_SIGNS', NAME, 'without any of these signs: @ : ; ! ? /'],
    [
      'AUTHORITY_WORDS_LIKE_NUMBER',
      'What should the form say you are?',
      'Please take out every long number, also a phone number.',
    ],
  ])('hears what to take out: %s', async (why, label, words) => {
    await toWho();
    fireEvent.click(screen.getByLabelText('Someone else who may sign'));
    answers[WHO] = wrong(why);
    await press('Show the form');
    expect(alerts()).toContain(words);
    expect(document.activeElement).toBe(screen.getByLabelText(label));
  });

  it('is sent once, however often Enter is pressed', async () => {
    await toWho();
    fillIn();
    const arrived = waiting(WHO);
    const enter = () => fireEvent.submit(screen.getByLabelText(NAME));
    enter();
    enter();
    await pass(0);
    expect(times(WHO)).toBe(1);
    arrived[0]?.(await now({ ...FOR, says: SIGNED_BY_ADA }, true, basisOf(FOR))());
    await pass(0);
    expect(heading()).toBe('Please read this form');
  });

  it('sees where messages will go before saying that it is right', async () => {
    await toRead();
    await press('Go on to sign');
    expect(heading()).toBe(SAYS.question);
    expect(text()).toContain('Name of the signerAda InventedPhone of the signer0491 570 156');
  });

  it('loses nothing when the clock jumped after the form was read', async () => {
    await toRead();
    const real = endsAt;
    vi.setSystemTime(Date.now() + 400_000);
    endsAt = real + 400_000;
    await pass(1000);
    expect(heading()).toBe('Please read this form');
    expect(text()).toContain('Ada Invented signs for Zoë Invented');
    await press('Change who signs');
    expect([typed(NAME), typed(PHONE)]).toEqual([ADA.name, ADA.phone]);
    await press('Show the form');
    await press('Go on to sign');
    await press(SAYS.yes);
    answers[SIGN] = nothing;
    await signs('Ada Invented');
    expect(bodies(SIGN)).toMatchObject([
      { fingerprint: 'print-ada', signer: { ...ADA, authority: 'PARENT' } },
    ]);
  });

  it('can be corrected after the form was read, and nothing typed is lost', async () => {
    await toRead();
    await press('Change who signs');
    expect(heading()).toBe(TITLE);
    expect(typed(NAME)).toBe('Ada Invented');
    expect(screen.getByLabelText<HTMLInputElement>('A parent').checked).toBe(true);
    type(NAME, 'Ada Other');
    await press('Show the form');
    expect(bodies(WHO)[1]).toMatchObject({ signer: { name: 'Ada Other' } });
  });

  it('hears whose name is asked for when another one was typed', async () => {
    await toRead();
    await press('Go on to sign');
    await press(SAYS.yes);
    answers[SIGN] = () =>
      Response.json(
        { type: 'about:blank', status: 422, code: 'signature-wrong', wrong: ['OTHER_NAME'] },
        { status: 422 },
      );
    await signs('Zoë Invented');
    expect(alerts()).toContain("This isn't the name of whoever signs this form.");
  });

  it('keeps what was typed while it is covered and when an answer is lost', async () => {
    await toWho();
    fillIn();
    type(EMAIL, 'ada@home');
    await look('hidden');
    await look('visible');
    expect(typed(NAME)).toBe('Ada Invented');
    answers[WHO] = unreachable;
    await press('Show the form');
    expect(alerts()).toBe("We couldn't send it. Please try again.");
    expect(typed(EMAIL)).toBe('ada@home');
  });

  it('reads the form again after a change by Staff, with what was typed', async () => {
    await toRead();
    await press('Go on to sign');
    form({ signsFor: { version: 4, name: 'Zoë Corrected', born: '3 April 2015' } });
    await pass(5000);
    expect(heading()).toBe(TITLE);
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
    expect(text()).toContain('Zoë Corrected');
    expect(typed(NAME)).toBe('Ada Invented');
  });

  it.each<[string, () => void]>([
    [
      'the words are of other details',
      () => {
        answers[WHO] = now({ ...FOR, says: SIGNED_BY_ADA }, true, 'another basis');
      },
    ],
    [
      'the server refuses it',
      () => {
        answers[WHO] = problem(409, 'pack-changed');
      },
    ],
  ])('sees first what Staff changed when %s', async (_, change) => {
    await toWho();
    fillIn();
    change();
    form({ signsFor: { version: 4, name: 'Zoë Corrected', born: '3 April 2015' } });
    await press('Show the form');
    expect(heading()).toBe(TITLE);
    expect(alerts()).toMatch(/changed something on this form/);
    expect(text()).toContain('Zoë Corrected');
    expect(typed(NAME)).toBe('Ada Invented');
  });

  it('is the patient after all when Staff change that', async () => {
    await toRead();
    form(SAYS);
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(text()).not.toContain('Ada');
    expect(alerts()).toMatch(/changed something on this form/);
    await press('Go on to sign');
    await press(SAYS.yes);
    answers[SIGN] = nothing;
    await signs('Zoë Invented');
    expect(bodies(SIGN)[0]).not.toHaveProperty('signer');
  });

  /** The server doesn't count who signs as a part of the basis. */
  it('is the patient after all, also from the signature', async () => {
    await toRead();
    await press('Go on to sign');
    await press(SAYS.yes);
    expect(heading()).toBe('Your signature');
    sameBasis(SAYS, FOR);
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
    expect(document.activeElement?.textContent).toMatch(/changed something/);
    expect(text()).not.toContain('Ada');
  });

  it('can say that something is wrong before anything else', async () => {
    await toWho();
    fillIn();
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(bodies(RETURN)).toEqual([{ version: 3, problem: 'NAME' }]);
    expect(heading()).toBe('Thank you');
  });

  it('leaves nothing for whoever comes next', async () => {
    await toWho();
    fillIn();
    form(undefined);
    await scan('second');
    form(FOR);
    await give('3/4/2015');
    expect(heading()).toBe(TITLE);
    expect(typed(NAME)).toBe('');
    expect(document.body.innerHTML).not.toContain('Ada');
  });

  it('types everything again when the date of birth is asked for again', async () => {
    await toRead();
    form();
    await pass(5000);
    expect(heading()).toBe('First, the date of birth');
    form(FOR);
    await give('3/4/2015');
    expect(heading()).toBe(TITLE);
    expect(typed(NAME)).toBe('');
  });
});

describe('the time', () => {
  it('is over after a warning, and nothing stays', async () => {
    await read();
    await pass(239_000);
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(2000);
    expect(screen.getByRole('dialog', { name: 'Do you need more time?' }).textContent).toContain(
      'It will close in less than 1 minute.',
    );
    expect(document.activeElement?.textContent).toBe('I need more time');
    await pass(60_000);
    expect(heading()).toBe('The form has closed');
    expect(text()).not.toContain('Zoë');
    // Asking by itself is no sign of a person.
    expect(times(STAY)).toBe(0);
  });

  it('begins again with "I need more time"', async () => {
    await read();
    await pass(250_000);
    await press('I need more time');
    expect(times(STAY)).toBe(1);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(heading()).toBe('Please read this form');
    await pass(230_000);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(text()).toContain('Zoë Invented');
  });

  it('begins again with the Escape key too', async () => {
    await read();
    await pass(250_000);
    fireEvent(screen.getByRole('dialog'), new Event('cancel', { cancelable: true }));
    await pass(0);
    expect(times(STAY)).toBe(1);
  });

  it.each(['pointerdown', 'keydown', 'wheel', 'input'])(
    'goes on while somebody reads (%s), without a question for each touch',
    async (what) => {
      await read();
      for (let count = 0; count < 60; count++) {
        fireEvent(window, new Event(what));
        await pass(10_000);
      }
      expect(heading()).toBe('Please read this form');
      expect(screen.queryByRole('dialog')).toBeNull();
      expect(times(STAY)).toBeLessThan(65);
    },
  );

  it('is asked for once, however many keys are pressed during the warning', async () => {
    await read();
    await pass(250_000);
    const arrived = waiting(STAY);
    for (let count = 0; count < 20; count++) {
      fireEvent.keyDown(window);
      await pass(100);
    }
    expect(times(STAY)).toBe(1);
    arrived[0]?.(await now(SAYS, true)());
    await pass(0);
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('says in the warning when the server does not answer', async () => {
    await read();
    await pass(250_000);
    answers[LOOK] = unreachable;
    answers[STAY] = unreachable;
    await press('I need more time');
    expect(screen.getByRole('dialog').textContent).toContain('the form can still close');
    form(SAYS);
    await pass(1000);
    await press('I need more time');
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('stays when this address calls too often, and says why more time must wait', async () => {
    const visible = () =>
      screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent);
    await read();
    await pass(230_000);
    answers[LOOK] = tooMany(45);
    answers[STAY] = tooMany(45);
    await pass(15_000);
    const before = asked.length;
    await press('I need more time');
    expect(screen.getByRole('dialog').textContent).toContain(
      "there's too much traffic from your network",
    );
    // The server is there, so nothing else is wrong.
    expect(screen.getByRole('status').textContent).toBe('');
    form(SAYS);
    await pass(30_000);
    // Longer than without any answer, but nobody asks before the server said.
    expect(visible()).toEqual(['Please read this form']);
    expect(asked).toHaveLength(before);
    await pass(15_000);
    expect(times(STAY)).toBe(1);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(visible()).toEqual(['Please read this form']);
  });

  it('is covered when this address still calls too often after that', async () => {
    await read();
    answers[LOOK] = tooMany(45);
    await pass(75_000);
    expect(screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent)).toEqual([
      'One moment',
    ]);
    form(SAYS);
    await pass(45_000);
    expect(heading()).toBe('Please read this form');
  });

  it('ends once for all after the longest one, which is said without an offer', async () => {
    await read();
    canStay = false;
    await pass(241_000);
    const last = () => screen.queryByRole('dialog', { name: 'This form will close soon' });
    expect(last()?.textContent).toContain('close in less than 1 minute');
    expect(screen.queryByRole('button', { name: 'I need more time' })).toBeNull();
    await press('Go on');
    await pass(10_000);
    expect(last()).toBeNull();
    expect(text()).toContain('Zoë Invented');
    await pass(50_000);
    expect(heading()).toBe('The form has closed');
  });

  it('hides the form at its end also without the server', async () => {
    await read();
    answers[LOOK] = unreachable;
    answers[STAY] = unreachable;
    await pass(300_000);
    expect(heading()).toBe('One moment');
    expect(document.body.innerHTML).not.toContain('Zoë');
    form(SAYS);
    await pass(5000);
    expect(heading()).toBe('The form has closed');
  });

  it('covers the details when the server has not answered for a while', async () => {
    const visible = () =>
      screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent);
    await read();
    await pass(5000);
    answers[LOOK] = unreachable;
    await pass(10_000);
    expect(visible()).toEqual(['Please read this form']);
    expect(screen.getByRole('status').textContent).toMatch(/^There is a problem/);
    await pass(8000);
    expect(visible()).toEqual(['One moment']);
    expect(screen.getByRole('status').textContent).toMatch(/^There is a problem/);
    form(SAYS);
    await pass(5000);
    expect(visible()).toEqual(['Please read this form']);
  });

  it('is over in time also when somebody sets the clock back', async () => {
    await read();
    answers[LOOK] = unreachable;
    vi.setSystemTime(Date.now() - 3_600_000);
    await pass(301_000);
    expect(heading()).toBe('One moment');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('is over in time also when the other clock stopped while the tablet slept', async () => {
    await read();
    answers[LOOK] = unreachable;
    vi.setSystemTime(Date.now() + 301_000);
    await pass(1000);
    expect(heading()).toBe('One moment');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('is over for the same reason when the server notices it a little earlier', async () => {
    await read();
    await pass(297_000);
    answers[LOOK] = closed;
    await look('hidden');
    await look('visible');
    expect(heading()).toBe('The form has closed');
  });

  it('is only over when the server says so, because a clock can jump', async () => {
    await read();
    const real = endsAt;
    vi.setSystemTime(Date.now() + 400_000);
    endsAt = real + 400_000;
    await pass(1000);
    expect(heading()).toBe('Please read this form');
  });
});

describe('whoever comes next', () => {
  const visible = () => screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent);

  it('sees nothing after the tablet slept until the server has answered', async () => {
    await read();
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await look('hidden');
    expect(visible()).toEqual(['One moment']);
    let answer: (response: Response) => void = () => undefined;
    const waits = () =>
      new Promise<Response>((resolve) => {
        answer = resolve;
      });
    answers[LOOK] = waits;
    answers[STAY] = waits;
    await look('visible');
    expect(visible()).toEqual(['One moment']);
    form(SAYS);
    answer(await now(SAYS)());
    await pass(0);
    expect(visible()).toEqual(["What isn't right?"]);
    // Nothing chosen was lost.
    expect(screen.getByLabelText<HTMLInputElement>('A name').checked).toBe(true);
    expect(document.activeElement).toBe(document.querySelector('h1'));

    screen.getByLabelText('A name').focus();
    await look('hidden');
    await look('visible');
    expect(document.activeElement).toBe(screen.getByLabelText('A name'));

    await look('hidden');
    await pass(600_000);
    await look('visible');
    expect(visible()).toEqual(['The form has closed']);
  });

  it('sees nothing in a page that the Back button brings back', async () => {
    await read();
    await comeBack();
    expect(heading()).toBe('Received a request for records?');
    // Its own one, because another page can have a newer one by now.
    expect(bodies(LEAVE)).toEqual([{ form: FORM }]);
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it.each<[string, Answer, string]>([
    ['a new code replaced it', closed, 'This form is closed'],
    ['another form was opened', problem(404, 'not-found'), 'This form is closed'],
    ['it cannot go on', problem(403, 'not-possible-now'), "This form can't be used now"],
    [
      'the practice is suspended',
      problem(403, 'practice-suspended'),
      "This form can't be used now",
    ],
  ])('sees no form after %s', async (_, answer, title) => {
    await read();
    answers[LOOK] = answer;
    await pass(5000);
    expect(heading()).toBe(title);
    expect(text()).toContain('Nothing was signed');
    expect(document.body.innerHTML).not.toContain('Zoë');
    const before = times(LOOK);
    form(SAYS);
    await pass(60_000);
    expect(times(LOOK)).toBe(before);
    expect(heading()).toBe(title);
    // It would be there again when the practice can go on.
    expect(bodies(LEAVE)).toEqual(title.includes("can't") ? [{ form: FORM }] : []);
  });
});

/** Story 2.6. Everything above is the same there. */
describe("the patient's own phone", () => {
  beforeEach(() => {
    device = 'PHONE';
    idle = 1800;
  });
  const visible = () => screen.getAllByRole('heading', { level: 1 }).map((one) => one.textContent);
  const drawn = () => document.querySelector('[role="img"] path')?.getAttribute('d');

  async function toDrawing() {
    await read();
    await press('Go on to sign');
    await press(SAYS.yes);
    const pad = screen.getByRole('img');
    pad.setPointerCapture = () => undefined;
    pad.getBoundingClientRect = () => new DOMRect(0, 0, 500, 200);
    fireEvent.pointerDown(pad, { pointerId: 1, button: 0, clientX: 50, clientY: 50 });
    fireEvent.pointerMove(pad, { pointerId: 1, button: 0, clientX: 200, clientY: 100 });
    fireEvent.pointerUp(pad, { pointerId: 1, button: 0 });
    expect(drawn()).toBe('M100 100L400 200');
  }

  it('is never told to give a tablet back', async () => {
    await read();
    expect(text()).toContain("If you don't want to sign, please tell the staff.");
    form(FOR);
    await pass(5000);
    expect(heading()).toBe('Who signs this form?');
    expect(text()).not.toMatch(/tablet/i);
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(heading()).toBe('Thank you');
    expect(text()).toContain('Please speak to the staff.');
    expect(text()).not.toMatch(/tablet/i);
  });

  it('says at the end that the page can be closed', async () => {
    answers[SIGN] = nothing;
    await toDrawing();
    await press('Sign');
    expect(heading()).toBe('Thank you. You can close this page.');
    expect(text()).not.toMatch(/tablet/i);
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('says the same when only the answer was lost', async () => {
    answers[SIGN] = unreachable;
    await toDrawing();
    await press('Sign');
    answers[LOOK] = closed;
    answers[STAY] = closed;
    answers[SIGNED] = () => Response.json({ signed: true });
    await pass(5000);
    expect(heading()).toBe('Thank you. You can close this page.');
  });

  it('says whom to ask when it could not be saved too often', async () => {
    answers[SIGN] = problem(429, 'too-many-tries');
    await toDrawing();
    await press('Sign');
    expect(alerts()).toBe(
      'We tried to save it too many times. Please speak to the staff. They can see whether the form is signed.',
    );
  });

  it('has the words of the device of the last code', async () => {
    await read();
    device = 'TABLET';
    form();
    await scan('second');
    form(SAYS);
    await give('3/4/1961');
    expect(text()).toContain('please give the tablet back to the staff');
  });

  it('warns after 29 minutes, and closes after 30', async () => {
    await read();
    await pass(1_738_000);
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(3000);
    expect(document.activeElement?.textContent).toBe('I need more time');
    await press('I need more time');
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(1_741_000);
    expect(screen.getByRole('dialog', { name: 'Do you need more time?' })).toBeTruthy();
    await pass(60_000);
    expect(heading()).toBe('The form has closed');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  /** No timer runs meanwhile, and one of the two clocks stands still. */
  async function sleep(minutes: number) {
    await look('hidden');
    vi.setSystemTime(Date.now() + minutes * 60_000);
  }

  it('goes on where it was after ten minutes of sleep, on another network', async () => {
    await toDrawing();
    answers[LOOK] = unreachable;
    answers[STAY] = unreachable;
    await sleep(10);
    await look('visible');
    expect(visible()).toEqual(['One moment']);
    expect(screen.getByRole('status').textContent).toMatch(/^There is a problem/);
    form(SAYS);
    await pass(5000);
    expect(visible()).toEqual(['Your signature']);
    expect(drawn()).toBe('M100 100L400 200');
    answers[SIGN] = nothing;
    await press('Sign');
    expect(heading()).toBe('Thank you. You can close this page.');
  });

  it('keeps what was typed before the date of birth was sent', async () => {
    await open(`/#form=${CODE}`);
    fireEvent.change(field(), { target: { value: '3/4' } });
    await sleep(10);
    await look('visible');
    expect(visible()).toEqual(['First, the date of birth']);
    expect(field().value).toBe('3/4');
  });

  it('shows nothing after forty minutes of sleep', async () => {
    await toDrawing();
    await sleep(40);
    await look('visible');
    expect(visible()).toEqual(['The form has closed']);
    expect(text()).toContain('ask the staff for a new code');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });
});

/** Story 7.1. After the right date of birth, everything is the same as on a phone. */
describe('a form from an email', () => {
  const TOKEN = 'invented-token_1';
  /** The page asks whether the system runs before it knows its address. */
  const aboutForms = () => asked.filter(({ what }) => what !== 'GET status');
  const fromEmail = (says: object = SAYS) =>
    Response.json({
      ...{ form: FORM, device },
      now: {
        ...{ secondsLeft: idle, secondsUntilWarning: idle - 60, canStay: true },
        ...('signsFor' in says ? { says: null, ...says } : { says, signsFor: null }),
        basis: basisOf(says),
      },
    });
  const NUMBER = 'The number is in the email.';
  const link = (token = TOKEN) => open(`/#sign=${token}`);
  async function readAtHome() {
    form(SAYS);
    await link();
    await give('3/4/1961');
    expect(heading()).toBe('Please read this form');
  }
  async function toTyping() {
    await readAtHome();
    await press('Go on to sign');
    await press(SAYS.yes);
    fireEvent.click(screen.getByLabelText('Type my name'));
    fireEvent.change(screen.getByLabelText('Your full name, as it is on this form'), {
      target: { value: 'Zoë Invented' },
    });
    fireEvent.click(screen.getByRole('checkbox'));
  }

  beforeEach(() => {
    device = 'EMAIL';
    idle = 1800;
    answers[EMAILED] = () => {
      again();
      return fromEmail();
    };
  });

  it('asks the server nothing before somebody typed a date', async () => {
    const before = window.history.length;
    await link();
    expect(heading()).toBe('First, the date of birth');
    expect(window.location.pathname + window.location.hash).toBe('/');
    expect(window.history.length).toBe(before);
    expect(document.body.innerHTML).not.toContain(TOKEN);
    expect([localStorage.length, sessionStorage.length]).toEqual([0, 0]);
    expect(text()).not.toMatch(/record|medical|tablet|staff/i);
    await look('hidden');
    await look('visible');
    fireEvent.pointerDown(document.body);
    await pass(3_600_000);
    expect(aboutForms()).toEqual([]);
    expect(heading()).toBe('First, the date of birth');
  });

  it('opens with the link and the date, which are sent together', async () => {
    await readAtHome();
    expect(aboutForms()).toEqual([
      { what: EMAILED, body: { token: TOKEN, dateOfBirth: '3/4/1961' } },
    ]);
    expect(text()).toContain(`please phone the practice. ${NUMBER}`);
    expect(text()).not.toMatch(/tablet/i);
    await pass(5000);
    expect(times(LOOK)).toBe(1);
  });

  it('can be for somebody else who signs', async () => {
    answers[EMAILED] = () => fromEmail(FOR);
    form(FOR);
    await link();
    await give('3/4/2015');
    expect(heading()).toBe('Who signs this form?');
  });

  it('says what is wrong at the field, and can be tried again with the same link', async () => {
    await link();
    answers[EMAILED] = problem(422, 'birth-date-wrong');
    await give('4/4/1961');
    expect(alerts()).toBe(
      `This isn't the date of birth on the form. Please check what you typed. If it's right, phone the practice. ${NUMBER}`,
    );
    expect(document.activeElement).toBe(field());
    expect(field().getAttribute('aria-invalid')).toBe('true');
    answers[EMAILED] = problem(422, 'not-a-date');
    await give('soon');
    expect(alerts()).toBe('Please type the day, month and year, such as 23/4/1961.');
    answers[EMAILED] = unreachable;
    await give('3/4/1961');
    expect(alerts()).toBe("We couldn't check it. Please try again.");
    expect(field().value).toBe('3/4/1961');
    form(SAYS);
    answers[EMAILED] = () => fromEmail();
    await press('Show the form');
    expect(heading()).toBe('Please read this form');
    expect(bodies(EMAILED).map((body) => (body as { token: string }).token)).toEqual(
      Array(4).fill(TOKEN),
    );
  });

  it('is sent once, however often it is pressed', async () => {
    answers[EMAILED] = never;
    await link();
    await give('3/4/1961');
    await press('Checking');
    fireEvent.submit(field());
    expect(times(EMAILED)).toBe(1);
  });

  it.each<[string, Answer, string, string]>([
    ['refused', problem(403, 'link-refused'), "This link doesn't work", 'the newest email'],
    ['locked', problem(409, 'form-locked'), 'Too many tries', "date of birth didn't match"],
    ['stopped', problem(403, 'not-possible-now'), "This form can't be used now", 'Nothing was'],
  ])(
    'that is %s says whom to phone, and nothing about the form',
    async (_, answer, title, says) => {
      answers[EMAILED] = answer;
      await link();
      await give('3/4/1961');
      expect(heading()).toBe(title);
      expect(text()).toContain(says);
      expect(text().toLowerCase()).toContain('phone the practice');
      expect(text()).toContain(NUMBER);
      expect(text()).not.toMatch(/staff|code|tablet/i);
      await pass(60_000);
      expect(aboutForms()).toHaveLength(1);
    },
  );

  it('hears about blocked cookies before a try is used up', async () => {
    vi.spyOn(navigator, 'cookieEnabled', 'get').mockReturnValue(false);
    await link();
    expect(heading()).toBe('This browser blocks cookies');
    expect(text()).toContain('then open the link in your email again');
    expect(aboutForms()).toEqual([]);
  });

  it('says that it can be the cookies when the form is gone at once', async () => {
    await readAtHome();
    answers[LOOK] = closed;
    await pass(5000);
    expect(heading()).toBe('This form is closed');
    expect(text()).toContain('this browser blocks cookies');
    expect(text()).toContain(NUMBER);
  });

  it('closes when it was opened in another browser', async () => {
    await readAtHome();
    await pass(5000);
    answers[LOOK] = closed;
    await pass(5000);
    expect(heading()).toBe('This form is closed');
    expect(text()).toContain('or it was opened somewhere else');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('warns after 29 minutes, closes after 30, and says how to go on', async () => {
    await readAtHome();
    await pass(1_741_000);
    expect(screen.getByRole('dialog', { name: 'Do you need more time?' })).toBeTruthy();
    await pass(60_000);
    expect(heading()).toBe('The form has closed');
    expect(text()).toContain('open the link in your email again');
    expect(text()).not.toMatch(/staff|code/i);
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('says before the longest time is over that the link still works then', async () => {
    form(SAYS);
    canStay = false;
    await link();
    await give('3/4/1961');
    await pass(5000);
    await pass(1_741_000);
    expect(screen.getByRole('dialog', { name: 'This form will close soon' }).textContent).toContain(
      "If you'd like to go on then, open the link in your email again.",
    );
  });

  it('is signed as everywhere, and then the page can be closed', async () => {
    answers[SIGN] = nothing;
    await toTyping();
    await press('Sign');
    expect(heading()).toBe('Thank you. You can close this page.');
    expect(text()).toContain('The practice can see it');
    expect(document.body.innerHTML).not.toContain('Zoë');
  });

  it('says whom to phone when nobody knows whether it was signed', async () => {
    answers[SIGN] = unreachable;
    await toTyping();
    await press('Sign');
    [LOOK, STAY].forEach((what) => (answers[what] = closed));
    answers[SIGNED] = () => Response.json({ signed: false });
    await pass(5000);
    expect(text()).toContain("We can't say here whether it is signed. Please phone the practice.");
  });

  it('says whom to phone when it could not be saved too often', async () => {
    answers[SIGN] = problem(429, 'too-many-tries');
    await toTyping();
    await press('Sign');
    expect(alerts()).toBe(
      `We tried to save it too many times. Please phone the practice. They can see whether the form is signed. ${NUMBER}`,
    );
  });

  it('can be sent back, and says what happens then', async () => {
    await readAtHome();
    await press("Something isn't right");
    fireEvent.click(screen.getByLabelText('A name'));
    await press('Close the form and tell the staff');
    expect(heading()).toBe('Thank you');
    expect(text()).toContain('The practice can correct it and email you a new link.');
  });

  /** Another link that is pasted into the same page. */
  async function paste(address: string) {
    window.history.replaceState(null, '', address);
    fireEvent(window, new HashChangeEvent('hashchange'));
    await pass(0);
  }

  it('in the same page closes the form that is open there before it opens', async () => {
    await readAtHome();
    const [leaves] = [waiting(LEAVE)];
    await paste('/#sign=second');
    expect(heading()).toBe('First, the date of birth');
    expect(document.body.innerHTML).not.toContain('Zoë');
    expect(bodies(LEAVE)).toEqual([{ form: FORM }]);
    await give('3/4/1961');
    expect(times(EMAILED)).toBe(1);
    leaves[0]?.(nothing());
    await pass(0);
    expect(bodies(EMAILED)[1]).toEqual({ token: 'second', dateOfBirth: '3/4/1961' });
    expect(heading()).toBe('Please read this form');
  });

  it('gives way to a code, whose device then counts', async () => {
    await link();
    device = 'PHONE';
    form();
    await scan(CODE);
    expect(bodies(OPEN)).toEqual([{ code: CODE }]);
    form(SAYS);
    await give('3/4/1961');
    expect([times(EMAILED), times(DATE)]).toEqual([0, 1]);
    expect(text()).toContain('please tell the staff');
  });

  it('leaves nothing open when the answer comes after the page is gone', async () => {
    const [arrived] = [waiting(EMAILED)];
    await link();
    await give('3/4/1961');
    await comeBack();
    expect(heading()).toBe('Received a request for records?');
    arrived[0]?.(fromEmail());
    await pass(0);
    expect(heading()).toBe('Received a request for records?');
    expect(bodies(LEAVE)).toContainEqual({ form: FORM });
  });

  it('that only asked for the date closes nothing that another page opened', async () => {
    await link();
    await comeBack();
    expect(heading()).toBe('Received a request for records?');
    expect(times(LEAVE)).toBe(0);
    cleanup();
    // When an answer was lost, it can be open because of this page.
    answers[EMAILED] = unreachable;
    await link();
    await give('3/4/1961');
    await comeBack();
    expect(bodies(LEAVE)).toEqual([{}]);
  });

  it('shows nothing after the page is loaded again, and says where the link is', async () => {
    await readAtHome();
    cleanup();
    await open('/');
    expect(heading()).toBe('Received a request for records?');
    expect(text()).toContain('open the link in your email');
    expect(bodies(LEAVE)).toEqual([{}]);
  });

  it('at the address of an Old Practice is still this one', async () => {
    await open(`/upload#sign=${TOKEN}`);
    expect(heading()).toBe('First, the date of birth');
    expect(aboutForms()).toEqual([]);
  });
});
