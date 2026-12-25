import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import './i18n';

const FORM = '0190c1a0-0000-7000-8000-00000000000f';
const CODE = 'invented-code_1';
const SAYS = {
  version: 3,
  name: 'Zoë Invented',
  dateOfBirth: '1961-04-03',
  previousName: 'Zoë Before',
  email: 'zoe@patient.example',
  phone: '0491570006',
  someoneElseSigns: false,
  practice: 'Red Gum Clinic',
  practicePhone: '0255501234',
  oldPractices: [
    { name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
    { name: 'Hill Rooms', suburb: 'Dubbo', state: 'NSW' },
  ],
};
const nothing = () => new Response(null, { status: 204 });
const problem = (status: number, code: string) => () =>
  Response.json({ type: 'about:blank', status, code }, { status });
const closed = problem(401, 'not-signed-in');
const unreachable = () => Promise.reject(new TypeError('failed'));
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
const again = () => {
  endsAt = Date.now() + 300_000;
};
/** What the form says now, or nothing before the right date of birth. */
const now =
  (says?: object, isActivity = false): Answer =>
  () => {
    if (isActivity) {
      again();
    }
    const secondsLeft = Math.ceil((endsAt - Date.now()) / 1000);
    return secondsLeft <= 0
      ? closed()
      : Response.json({
          secondsLeft,
          secondsUntilWarning: Math.max(0, secondsLeft - 60),
          canStay,
          says: says ?? null,
        });
  };
/** Every answer about the form says this from now on. */
function form(says?: object) {
  answers[LOOK] = now(says);
  answers[STAY] = now(says, true);
}
const opened = (form = FORM) =>
  Response.json({ form, secondsLeft: 300, secondsUntilWarning: 240, canStay: true });
const OPEN = 'POST forms/open';
const LEAVE = 'POST forms/leave';
const LOOK = `GET forms/${FORM}`;
const STAY = `POST forms/${FORM}/active`;
const DATE = `POST forms/${FORM}/date-of-birth`;
const RETURN = `POST forms/${FORM}/return`;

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
  it.each(['/', '/#reference=7KQ-4TX', '/anything#form'])(
    'at %s shows no form, and ends the one that was open',
    async (address) => {
      await open(address);
      expect(heading()).toBe('FilesAcross');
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
    expect(heading()).toBe('FilesAcross');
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
  it('says everything before anybody signs', async () => {
    await read();
    for (const fact of [
      ...['Zoë Invented', 'Zoë Before', '3 April 1961', '0491 570 006', 'zoe@patient.example'],
      ...['separate company', 'viruses', 'then deletes them', 'never asks you for money'],
      ...['child lives now', 'Please phone Red Gum Clinic on (02) 5550 1234'],
    ]) {
      expect(text()).toContain(fact);
    }
    expect(screen.queryByRole('button', { name: /sign/i })).toBeNull();
    expect(screen.queryByRole('link')).toBeNull();
    expect(document.title).not.toMatch(/Zo/);
  });

  it('has one whole paragraph for each Old Practice, which names no other', async () => {
    await read();
    const paragraphs = screen
      .getAllByText(/may charge a fee/)
      .map((paragraph) => paragraph.textContent);
    expect(paragraphs).toHaveLength(2);
    const [harbour = '', hill = ''] = paragraphs;
    expect(harbour).toContain('Harbour Medical in Nowra, NSW');
    expect(harbour).not.toMatch(/Hill|Dubbo/);
    expect(hill).not.toMatch(/Harbour|Nowra/);
    for (const fact of ['Red Gum Clinic', 'Zoë Invented', '3 April 1961', 'pay them directly']) {
      expect(harbour).toContain(fact);
      expect(hill).toContain(fact);
    }
  });

  it('says the rest in the same words for one Old Practice and for several', async () => {
    const rest = () => screen.getByRole('region', { name: 'What you should know' }).textContent;
    await read();
    const several = rest();
    expect(several).not.toMatch(/Harbour|Hill/);
    form({ ...SAYS, oldPractices: SAYS.oldPractices.slice(0, 1) });
    await pass(5000);
    expect(screen.getAllByText(/may charge a fee/)).toHaveLength(1);
    expect(rest()).toBe(several);
  });

  it('leaves out what nobody filled in, and says who signs', async () => {
    await read();
    form({ ...SAYS, previousName: null, email: null, someoneElseSigns: true });
    await pass(5000);
    expect(text()).not.toContain('Previous name');
    expect(text()).toContain('Someone else signs this form for Zoë Invented.');
  });

  it('says when Staff changed something, and nothing about a new appointment', async () => {
    await read();
    form({ ...SAYS, version: 4 });
    await pass(5000);
    expect(alerts()).toBe('');
    form({ ...SAYS, version: 5, name: 'Zoë Corrected' });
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
    form({ ...SAYS, version: 4, name: 'Zoë Corrected' });
    await pass(5000);
    expect(heading()).toBe('Please read this form');
    expect(alerts()).toMatch(/changed something on this form/);
  });

  it('is said also when the page was covered', async () => {
    await read();
    await look('hidden');
    form({ ...SAYS, version: 4, name: 'Zoë Corrected' });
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
    form({ ...SAYS, version: 4, name: 'Zoë Corrected' });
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
    form({ ...SAYS, version: 4, name: 'Zoë Corrected' });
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

  it('ends once for all after the longest one, which is said without an offer', async () => {
    await read();
    canStay = false;
    await pass(241_000);
    const last = () => screen.queryByRole('dialog', { name: 'This form will close soon' });
    expect(last()?.textContent).toContain('close in less than 1 minute');
    expect(screen.queryByRole('button', { name: 'I need more time' })).toBeNull();
    await press('Go on reading');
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
    expect(heading()).toBe('FilesAcross');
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
