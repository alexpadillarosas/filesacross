import { OUR_COLOUR } from '@filesacross/ui-tokens/practiceColour';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../../App';
import '../../i18n';
// Loaded before the clock stands still. The app loads it only for its own addresses.
import './PublicPage';
import { hasLongWord } from './form';

const PAGE = '0190c1a0-0000-7000-8000-0000000000a1';
const VISIT = '0190c1a0-0000-7000-8000-0000000000b1';
const SAYS = {
  ...{ page: PAGE, visit: VISIT, name: 'Red Gum Clinic', phone: '(02) 5550 1234' },
  ...{ colour: OUR_COLOUR, mostOldPractices: 3, codesPerHour: 3 },
  ...{ secondsLeft: 600, secondsUntilWarning: 540, canStay: true },
};
const OPEN = 'POST public-pages/open';
const STAY = `POST public-pages/${PAGE}/continue`;
const SEARCH = `POST public-pages/${PAGE}/search`;
const CHECK = `POST public-pages/${PAGE}/form`;
const ASK = `POST public-pages/${PAGE}/codes`;
const ENTER = `POST public-pages/${PAGE}/codes/enter`;
const SIGN = `POST public-pages/${PAGE}/signature`;
const problem =
  (status: number, code: string, more: object = {}) =>
  () =>
    Response.json({ type: 'about:blank', status, code, ...more }, { status });
const NONE = problem(404, 'page-not-available');
const few = (oldPractices: object[]) => ({ oldPractices, hasMore: false });
const json = (body: object) => () => Response.json(body);
const wrong = (...list: object[]) =>
  problem(422, 'public-form-wrong', {
    // As the server writes what there isn't.
    wrong: list.map((one) => ({ place: null, ...one })),
  });
const unreachable = () => Promise.reject(new TypeError('failed'));
const MINUTE = 60_000;
const HILL = { name: 'Hill Street Clinic', suburb: 'Dubbo', state: 'NSW' };
const HILLTOP = { name: 'Hilltop Rooms', suburb: 'Cowra', state: 'NSW' };
const ME = 'Invented Ada Quill';
// Made by the server. What stands in it doesn't matter here.
const FORM = {
  ...{ isUnder18: false, fingerprint: 'ab12', name: ME, born: '23 April 1961' },
  ...{ intro: 'An invented form.', detailsHeading: 'Details', details: [], agreeHeading: 'Agree' },
  ...{ oldPractices: ['Hill Street Clinic'], knowHeading: 'Know', know: [], question: 'Agree?' },
  ...{ takenAs: ['LISTED'], yes: 'Yes', agreement: 'Agreed.', ownSignature: 'Signature' },
};

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
const scrolled = vi.fn();
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const sent = (what: string) => asked.filter((one) => one.what === what).map((one) => one.body);
const text = () => document.body.textContent;
const box = (name: string) => screen.getByRole<HTMLInputElement>('textbox', { name });
const search = () => screen.getByRole<HTMLInputElement>('combobox');
const lines = () => screen.getAllByRole('option').map((one) => one.textContent);
const problemOf = (one: HTMLElement) =>
  (one.getAttribute('aria-describedby') ?? '')
    .split(' ')
    .map((id) => document.getElementById(id))
    .filter((found) => found?.getAttribute('role') === 'alert')
    .map((found) => found?.textContent)
    .join('');
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
function type(name: string, value: string) {
  fireEvent.change(box(name), { target: { value } });
}
async function look(value: string) {
  fireEvent.change(search(), { target: { value } });
  await pass(400);
}
async function goBack() {
  await act(async () => {
    const moved = new Promise((done) => {
      window.addEventListener('popstate', done, { once: true });
    });
    window.history.back();
    // The imitation of a browser goes back with its own clock.
    await vi.advanceTimersByTimeAsync(10);
    await moved;
  });
}
/** The next answer comes when the test says so. */
function held(what: string) {
  let come: (answer: Response) => void = () => undefined;
  answers[what] = () =>
    new Promise((done) => {
      come = done;
    });
  return async (answer: Response | Promise<Response>) => {
    come(await answer);
    await pass(0);
  };
}
async function open() {
  window.history.replaceState(null, '', '/p/red-gum-clinic');
  render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
  await pass(0);
}
async function toPerson() {
  await open();
  await press('Start the form');
  await press('For me');
}
async function toPractices() {
  await toPerson();
  type('Your full name', ME);
  type('Your date of birth', '23/4/1961');
  await press('Next');
  type('Your email address', 'ada@patient.example');
  await press('Next');
}
async function toWhole() {
  await toPractices();
  await look('hill');
  fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
  await press('Next');
  await press('Next');
}

beforeEach(() => {
  // The history of the imitated browser has its own clock, which must go on.
  vi.useFakeTimers();
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true;
  };
  HTMLDialogElement.prototype.close = function () {
    this.open = false;
  };
  Element.prototype.scrollIntoView = scrolled;
  scrolled.mockClear();
  asked = [];
  answers = {
    [OPEN]: json(SAYS),
    [STAY]: json(SAYS),
    [SEARCH]: json(few([HILL, HILLTOP])),
    [CHECK]: json(FORM),
  };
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

describe('the form on the public page', () => {
  /** SELF. */
  it('asks one group of questions at a time, and shows the whole form at the end', async () => {
    await open();
    await press('Start the form');
    expect(heading()).toBe('Who is this for?');
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
    expect(text()).toContain('Have the name of your old practice ready.');
    await press('For me');
    expect(heading()).toBe('Your details');
    type('Your full name', ME);
    type('Your date of birth', '23/4/1961');
    await press('Next');
    expect(heading()).toBe('How can we reach you?');
    type('Your email address', 'ada@patient.example');
    await press('Next');
    expect(heading()).toBe('Your old practice');
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: 'Hill Street Clinic, Dubbo, NSW' }));
    await pass(0);
    await press('Next');
    expect(heading()).toBe('Is someone helping you with this form?');
    expect(sent(CHECK)).toEqual([]);
    await press('Next');
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK)).toEqual([
      {
        form: expect.stringMatching(/^[0-9a-f-]{36}$/) as string,
        ...{ name: ME, dateOfBirth: '23/4/1961', previousName: '' },
        ...{ email: 'ada@patient.example', phone: '', oldPractices: [HILL] },
      },
    ]);
    expect(text()).toContain('Your old practice will learn that you now go to Red Gum Clinic.');
    expect(text()).toContain('will see the details that you typed here, also the contact details');
    expect(text()).toContain('FilesAcross is a separate company.');
    expect(text()).toContain('The old practice may charge a fee for the copy.');
    expect(text()).toContain('FilesAcross never asks you for money.');
    expect(text()).toContain('Please phone Red Gum Clinic on (02) 5550 1234.');
    expect(text()).not.toContain("You can't finish this form yet.");
    expect(text()).not.toContain('under 18');
    await press('Next');
    expect(heading()).toBe('Your email address');
  });

  /** OTHER and CHILD. */
  it('asks who somebody is who signs for another person', async () => {
    answers[CHECK] = json({ ...FORM, isUnder18: true });
    await open();
    await press('Start the form');
    await press('For someone else');
    expect(heading()).toBe('The person the records are about');
    type('Their full name', ME);
    type('Their date of birth', '23/4/2019');
    await press('Next');
    expect(heading()).toBe('How can we reach you both?');
    await press('Next');
    expect(problemOf(box('Their email address'))).toBe(
      'Please type an email address or a phone number.',
    );
    expect(document.activeElement).toBe(box('Their email address'));
    expect(problemOf(box('Your email address'))).toBe('Please type your email address.');
    expect(text()).toContain('Please choose as what you sign.');
    type('Their phone number', '(02) 5550 1111');
    type('Your full name', 'Invented Bo Quill');
    type('Your email address', 'bo@patient.example');
    fireEvent.click(screen.getByRole('radio', { name: /Someone else who may/ }));
    await press('Next');
    expect(text()).toContain('Please say what you are.');
    fireEvent.click(screen.getAllByRole('radio')[0] ?? document.body);
    await press('Next');
    expect(heading()).toBe('Their old practice');
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    // Nobody is asked for a helper.
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK)[0]).toMatchObject({
      ...{ email: '', phone: '(02) 5550 1111' },
      signer: { name: 'Invented Bo Quill', email: 'bo@patient.example', authority: 'PARENT' },
    });
    expect(text()).toContain(`${ME} is under 18.`);
  });

  /** WRONG. */
  it('says beside each field what is missing, and goes to the first', async () => {
    await toPerson();
    await press('Next');
    expect(heading()).toBe('Your details');
    expect(problemOf(box('Your full name'))).toBe('Please type the full name.');
    expect(problemOf(box('Your date of birth'))).toContain('such as 23/4/1961.');
    expect(document.activeElement).toBe(box('Your full name'));
    expect(asked.map((one) => one.what)).toEqual([OPEN]);
  });

  /** WRONG. */
  it('goes to the step of what the server finds wrong, and from there to the whole form', async () => {
    answers[CHECK] = wrong(
      { field: 'NAME', fault: 'LIKE_ADDRESS' },
      { field: 'EMAIL', fault: 'WRONG' },
    );
    await toWhole();
    expect(heading()).toBe('Your details');
    expect(problemOf(box('Your full name'))).toContain('a web address');
    expect(document.activeElement).toBe(box('Your full name'));
    expect(box('Your full name').value).toBe(ME);
    answers[CHECK] = wrong({ field: 'EMAIL', fault: 'WRONG' });
    await press('Save and go to the whole form');
    expect(heading()).toBe('How can we reach you?');
    expect(problemOf(box('Your email address'))).toBe("This isn't a complete email address.");
    answers[CHECK] = json(FORM);
    await press('Save and go to the whole form');
    expect(heading()).toBe('Please check your form');
  });

  it('keeps what was typed when nothing answers', async () => {
    answers[CHECK] = unreachable;
    await toWhole();
    expect(heading()).toBe('Is someone helping you with this form?');
    expect(text()).toContain("We couldn't check it.");
    answers[CHECK] = json(FORM);
    await press('Next');
    expect(heading()).toBe('Please check your form');
  });

  it('can be corrected from the whole form', async () => {
    await toWhole();
    await press('Correct: Your details');
    expect(box('Your full name').value).toBe(ME);
    type('Your full name', 'Invented Cy Quill');
    await press('Save and go to the whole form');
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK)[1]).toMatchObject({ name: 'Invented Cy Quill' });
  });

  /** What one field needs isn't what a name needs. */
  it('has its own words for why somebody may sign', async () => {
    await open();
    await press('Start the form');
    await press('For someone else');
    type('Their full name', ME);
    type('Their date of birth', '23/4/1961');
    await press('Next');
    type('Their email address', 'ada@patient.example');
    type('Your full name', 'Invented Bo Quill');
    type('Your email address', 'bo@patient.example');
    fireEvent.click(screen.getByRole('radio', { name: /Someone else who may/ }));
    type('What should the form say you are?', 'See invented.example');
    await press('Next');
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    answers[CHECK] = wrong({ field: 'AUTHORITY_WORDS', fault: 'LIKE_ADDRESS' });
    await press('Next');
    expect(heading()).toBe('How can we reach you both?');
    expect(text()).toContain('Please say only what you are');
    expect(text()).not.toContain('type only the name');
  });

  /** A name and a birth date never become those of somebody else without being seen. */
  it('shows the person again when the form is for someone else after all', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    fireEvent.click(screen.getByRole('checkbox'));
    type('The full name of the person who helps you', 'Invented Di Hand');
    await press('Next');
    await press('Correct: Who it is for');
    await press('For me');
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK)).toHaveLength(2);
    await press('Correct: Who it is for');
    await press('For someone else');
    expect(heading()).toBe('The person the records are about');
    expect(box('Their full name').value).toBe(ME);
    expect(sent(CHECK)).toHaveLength(2);
    await press('Next');
    expect(box('Your email address').value).toBe('ada@patient.example');
    type('Their phone number', '(02) 5550 1111');
    type('Your full name', 'Invented Bo Quill');
    fireEvent.click(screen.getAllByRole('radio')[0] ?? document.body);
    await press('Next');
    await press('Next');
    expect(heading()).toBe('Please check your form');
    const last = sent(CHECK).at(-1);
    expect(last).toMatchObject({ name: ME, signer: { email: 'ada@patient.example' } });
    expect(last).not.toHaveProperty('helper');
  });

  it('says so when the form has a chosen practice only as words', async () => {
    answers[CHECK] = json({ ...FORM, takenAs: ['TYPED'] });
    await toWhole();
    expect(text()).toContain('You chose Hill Street Clinic from the list, but the form has only');
    expect(screen.queryByText('Hill Street Clinic, Dubbo, NSW')).toBeNull();
    answers[CHECK] = json(FORM);
    await press('Correct: Old practices');
    await press('Save and go to the whole form');
    expect(text()).not.toContain('You chose');
    expect(screen.getByText('Hill Street Clinic, Dubbo, NSW')).toBeTruthy();
  });

  it('leaves the keyboard where it is while it sends', async () => {
    answers[CHECK] = wrong({ field: 'EMAIL', fault: 'WRONG' });
    await toWhole();
    const email = box('Your email address');
    expect(document.activeElement).toBe(email);
    const come = held(CHECK);
    await press('Save and go to the whole form');
    expect(screen.getByRole('button', { name: 'One moment' })).toBeTruthy();
    expect(document.activeElement).toBe(email);
    await come(problem(500, 'internal-error')());
    expect(text()).toContain("We couldn't check it.");
    expect(document.activeElement).toBe(email);
  });

  it('begins at the title when no field is wrong, but the list', async () => {
    answers[CHECK] = wrong({ field: 'OLD_PRACTICES', fault: 'TOO_MANY' });
    await toWhole();
    expect(heading()).toBe('Your old practice');
    expect(text()).toContain('There are too many old practices on this form.');
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
  });

  it('says how long to wait after too many calls', async () => {
    answers[CHECK] = () =>
      Response.json({ code: 'too-many' }, { status: 429, headers: { 'Retry-After': '90' } });
    await toWhole();
    expect(text()).toContain('Please wait 2 minutes, and then try again.');
    expect(text()).toContain('Everything that you typed is still here.');
  });

  it('asks for the helper only when there is one', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Next');
    expect(problemOf(box('The full name of the person who helps you'))).toContain('take away');
    type('The full name of the person who helps you', 'Invented Di Hand');
    await press('Next');
    expect(sent(CHECK)[0]).toMatchObject({ helper: 'Invented Di Hand' });
  });
});

describe('the search for an old practice', () => {
  /** SEARCH and SEARCH_LESS. */
  it('asks only once the typing stops, and never for less than 3 letters', async () => {
    await toPractices();
    await look('hi');
    expect(sent(SEARCH)).toEqual([]);
    fireEvent.change(search(), { target: { value: 'hil' } });
    await pass(399);
    fireEvent.change(search(), { target: { value: 'hill' } });
    await pass(399);
    expect(sent(SEARCH)).toEqual([]);
    await pass(1);
    expect(sent(SEARCH)).toEqual([{ text: 'hill' }]);
    expect(lines()).toEqual([
      'Hill Street Clinic, Dubbo, NSW',
      'Hilltop Rooms, Cowra, NSW',
      "It isn't in the list",
    ]);
    expect(text()).toContain('2 practices fit.');
    await look('hi');
    expect(screen.queryByRole('listbox')).toBeNull();
  });

  it('throws away what comes back for other letters', async () => {
    let late: (answer: Response) => void = () => undefined;
    answers[SEARCH] = () =>
      new Promise((done) => {
        late = done;
      });
    await toPractices();
    await look('hill');
    const first = late;
    answers[SEARCH] = json(few([HILLTOP]));
    await look('hillt');
    first(Response.json(few([HILL])));
    await pass(0);
    expect(lines()).toEqual(['Hilltop Rooms, Cowra, NSW', "It isn't in the list"]);
  });

  /** The server counts in the same way. */
  it.each([
    ['hil', true],
    ["O'B rëd", true],
    ['rëd', true],
    ['re\u0308d', true],
    ['r3d1e', true],
    ['a\u00adbc', true],
    ['李小龍', true],
    ['a b c', false],
    ['a a a', false],
    ['ki 2000', false],
    ['24/7', false],
    ['Ki fi-sh me', false],
  ])('knows whether "%s" has a word with three letters', (typed, isEnough) => {
    expect(hasLongWord(typed)).toBe(isEnough);
  });

  it('says so when no word has three letters', async () => {
    await toPractices();
    await look('a');
    expect(text()).not.toContain('at least 3 letters.');
    await look('a b c');
    expect(text()).toContain('Please type a word with at least 3 letters.');
    expect(text()).not.toContain('No practice fits');
    expect(sent(SEARCH)).toEqual([]);
  });

  it('never shows under other letters what was found before', async () => {
    await toPractices();
    await look('hill');
    expect(lines()).toHaveLength(3);
    const come = held(SEARCH);
    fireEvent.change(search(), { target: { value: 'bluegum' } });
    expect(screen.queryByRole('listbox')).toBeNull();
    fireEvent.keyDown(search(), { key: 'ArrowDown' });
    fireEvent.keyDown(search(), { key: 'Enter' });
    expect(text()).not.toContain('is on your form');
    await pass(400);
    expect(screen.queryByRole('listbox')).toBeNull();
    await come(Response.json(few([])));
    expect(text()).toContain('No practice fits.');
    answers[SEARCH] = json(few([HILL]));
    fireEvent.change(search(), { target: { value: 'hill' } });
    expect(text()).not.toContain('No practice fits.');
  });

  it('says that it is searching when it takes longer than a moment', async () => {
    await toPractices();
    const come = held(SEARCH);
    await look('hill');
    await pass(900);
    expect(text()).not.toContain('Searching.');
    await pass(100);
    const says = screen
      .getAllByRole('status')
      .find((one) => one.textContent.startsWith('Searching.'));
    expect(says?.className).not.toContain('sr-only');
    await come(Response.json(few([HILL])));
    expect(text()).not.toContain('Searching.');
    expect(lines()).toHaveLength(2);
  });

  it('says when there are more than it shows', async () => {
    answers[SEARCH] = json({ oldPractices: [HILL, HILLTOP], hasMore: true });
    await toPractices();
    await look('hill');
    expect(text()).toContain('These 2 practices fit best, but there are more.');
  });

  it('says how long to wait after too many calls', async () => {
    answers[SEARCH] = () =>
      Response.json({ code: 'too-many' }, { status: 429, headers: { 'Retry-After': '30' } });
    await toPractices();
    await look('hill');
    expect(text()).toContain('You can try again in 1 minute, or type the name and suburb instead.');
  });

  it('works with the keyboard alone', async () => {
    await toPractices();
    search().focus();
    await look('hill');
    const key = (name: string) => fireEvent.keyDown(search(), { key: name });
    const active = () =>
      document.getElementById(search().getAttribute('aria-activedescendant') ?? '')?.textContent;
    expect(active()).toBeUndefined();
    key('ArrowDown');
    expect(active()).toBe('Hill Street Clinic, Dubbo, NSW');
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(scrolled.mock.contexts[0]).toBe(screen.getAllByRole('option')[0]);
    key('ArrowUp');
    expect(active()).toBe("It isn't in the list");
    key('ArrowDown');
    key('ArrowDown');
    expect(active()).toBe('Hilltop Rooms, Cowra, NSW');
    key('Escape');
    expect(screen.queryByRole('listbox')).toBeNull();
    expect(search().getAttribute('aria-expanded')).toBe('false');
    key('ArrowDown');
    key('Enter');
    await pass(0);
    expect(text()).toContain('Hill Street Clinic is on your form.');
    expect(document.activeElement).toBe(
      screen.getByRole('button', { name: 'Add another old practice' }),
    );
  });

  /** NOT_LISTED. */
  it('lets somebody type what is not in the list', async () => {
    answers[SEARCH] = json(few([]));
    await toPractices();
    await look('Bluegum');
    expect(text()).toContain('No practice fits.');
    fireEvent.click(screen.getByRole('option', { name: "It isn't in the list" }));
    await pass(0);
    const name = box('Name of the old practice, as you know it');
    expect(name.value).toBe('Bluegum');
    expect(document.activeElement).toBe(name);
    for (const button of ['Next', 'Add this practice']) {
      await press(button);
      expect(problemOf(box('Its suburb or town'))).toBe('Please type its suburb or town.');
      expect(document.activeElement).toBe(box('Its suburb or town'));
    }
    type('Its suburb or town', 'Cobar');
    expect(problemOf(name)).toBe('');
    await press('Next');
    expect(text()).toContain('Please press "Add this practice"');
    await press('Add this practice');
    expect(text()).toContain('Bluegum, Cobar (as you wrote it)');
    await press('Next');
    await press('Next');
    expect(sent(CHECK)[0]).toMatchObject({ oldPractices: [{ name: 'Bluegum', suburb: 'Cobar' }] });
  });

  /** SEARCH_LIMIT. */
  it('still takes a typed one when nobody can search any more', async () => {
    answers[SEARCH] = problem(429, 'page-search-limit');
    await toPractices();
    await look('hill');
    expect(text()).toContain("You can't search at the moment.");
    await press('Type the name and suburb');
    expect(box('Name of the old practice, as you know it').value).toBe('hill');
  });

  it('can be tried again when nothing answers', async () => {
    answers[SEARCH] = unreachable;
    await toPractices();
    await look('hill');
    expect(text()).toContain("We couldn't search.");
    answers[SEARCH] = json(few([HILL]));
    await press('Search again');
    await pass(400);
    expect(lines()).toHaveLength(2);
  });

  /** SAME_TWICE and TEN. */
  it('takes each only once, and no more than fit on a form', async () => {
    await toPractices();
    const choose = async (name: RegExp) => {
      await look('hill');
      fireEvent.click(screen.getByRole('option', { name }));
      await pass(0);
    };
    await choose(/Hill Street/);
    await press('Add another old practice');
    expect(document.activeElement).toBe(search());
    await choose(/Hill Street/);
    expect(problemOf(search())).toBe('You have this one already.');
    await choose(/Hilltop/);
    await press('Add another old practice');
    fireEvent.change(search(), { target: { value: 'hill' } });
    await press('Next');
    expect(problemOf(search())).toContain('Please choose a practice from the list.');
    await pass(400);
    fireEvent.click(screen.getByRole('option', { name: "It isn't in the list" }));
    type('Name of the old practice, as you know it', ' hill  STREET clinic');
    type('Its suburb or town', 'Cobar');
    await press('Add this practice');
    expect(text()).toContain('You can name at most 3 old practices on one form.');
    expect(screen.queryByRole('button', { name: 'Add another old practice' })).toBeNull();
    await press('Remove: Hilltop Rooms');
    expect(text()).toContain("Hilltop Rooms isn't on your form any more.");
    expect(document.activeElement).toBe(
      screen.getByRole('button', { name: 'Add another old practice' }),
    );
  });

  /** ALIKE_TYPED: only the server knows that two typed ones are the same. */
  it('shows what the server says about one of them', async () => {
    answers[SEARCH] = json(few([]));
    await toPractices();
    await look('Bluegum');
    fireEvent.click(screen.getByRole('option', { name: "It isn't in the list" }));
    type('Its suburb or town', 'Cobar');
    await press('Add this practice');
    await press('Next');
    answers[CHECK] = wrong({ field: 'OLD_PRACTICE_NAME', fault: 'LIKE_SENTENCE', place: 0 });
    await press('Next');
    expect(heading()).toBe('Your old practice');
    const name = box('Name of the old practice, as you know it');
    expect(name.value).toBe('Bluegum');
    expect(problemOf(name)).toContain('This looks like a sentence.');
    expect(document.activeElement).toBe(name);
    type('Name of the old practice, as you know it', 'Blue Gum Rooms');
    await press('Save this practice');
    answers[CHECK] = wrong({ field: 'OLD_PRACTICE', fault: 'TWICE', place: 0 });
    await press('Save and go to the whole form');
    const row = screen.getAllByRole('listitem')[0];
    expect(row && within(row).getByRole('alert').textContent).toBe('You have this one already.');
  });
});

describe('an old practice that was typed', () => {
  const NAME = 'Name of the old practice, as you know it';
  const SUBURB = 'Its suburb or town';
  async function add(name: string, suburb: string) {
    await look(name);
    fireEvent.click(screen.getByRole('option', { name: "It isn't in the list" }));
    await pass(0);
    type(SUBURB, suburb);
    await press('Add this practice');
  }
  async function withTwo() {
    answers[SEARCH] = json(few([]));
    await toPractices();
    await add('Bluegum', 'Cobar');
    await press('Add another old practice');
    await add('Redgum', 'Nyngan');
  }
  const rows = () =>
    screen.getAllByRole('listitem').map((one) => one.querySelector('bdi')?.textContent);

  it('can be corrected, or left as it was', async () => {
    await withTwo();
    await press('Correct: Bluegum');
    type(NAME, 'Blue Gum');
    await press('Next');
    expect(problemOf(box(NAME))).toBe('Please press "Save this practice" or "Don\'t change it".');
    await press("Don't change it");
    expect(rows()).toEqual([
      'Bluegum, Cobar (as you wrote it)',
      'Redgum, Nyngan (as you wrote it)',
    ]);
    expect(document.activeElement).toBe(
      screen.getByRole('button', { name: 'Add another old practice' }),
    );
    await press('Correct: Bluegum');
    type(NAME, 'Blue Gum');
    await press('Save this practice');
    expect(rows()).toEqual([
      'Blue Gum, Cobar (as you wrote it)',
      'Redgum, Nyngan (as you wrote it)',
    ]);
    expect(text()).toContain('Blue Gum is changed on your form.');
    // Looking at one changes nothing, and stops nobody.
    await press('Correct: Redgum');
    await press('Next');
    expect(heading()).toBe('Is someone helping you with this form?');
  });

  it('is never replaced by another one that is typed after both fields were emptied', async () => {
    await withTwo();
    await press('Correct: Bluegum');
    type(NAME, '');
    type(SUBURB, '');
    type(NAME, 'Yellow Box');
    type(SUBURB, 'Hay');
    await press('Add this practice');
    expect(rows()).toEqual([
      'Bluegum, Cobar (as you wrote it)',
      'Redgum, Nyngan (as you wrote it)',
      'Yellow Box, Hay (as you wrote it)',
    ]);
    // With no room for another one, nothing is lost either, and the keyboard has a place.
    await press('Correct: Bluegum');
    type(NAME, '');
    type(SUBURB, '');
    await pass(0);
    expect(rows()).toHaveLength(3);
    expect(text()).toContain('You can name at most 3 old practices');
    expect(document.activeElement).not.toBe(document.body);
  });

  it('keeps what the server said about a second one', async () => {
    await withTwo();
    await press('Next');
    answers[CHECK] = wrong(
      { field: 'OLD_PRACTICE_NAME', fault: 'LIKE_SENTENCE', place: 0 },
      { field: 'OLD_PRACTICE_SUBURB', fault: 'LIKE_ADDRESS', place: 1 },
    );
    await press('Next');
    expect(box(NAME).value).toBe('Bluegum');
    const second = screen.getAllByRole('listitem')[1];
    expect(second && within(second).getByText(/a web address/)).toBeTruthy();
    type(NAME, 'Blue Gum');
    await press('Save this practice');
    // Now that one is in the fields.
    expect(box(NAME).value).toBe('Redgum');
    expect(problemOf(box(SUBURB))).toContain('a web address');
    expect(document.activeElement).toBe(box(SUBURB));
    // Without the one before it, it is still this one.
    await press('Remove: Blue Gum');
    expect(box(NAME).value).toBe('Redgum');
    type(SUBURB, 'Bourke');
    await press('Save this practice');
    expect(rows()).toEqual(['Redgum, Bourke (as you wrote it)']);
    answers[CHECK] = json({ ...FORM, takenAs: ['TYPED'] });
    await press('Save and go to the whole form');
    expect(heading()).toBe('Please check your form');
  });
});

describe('what somebody typed on the public page', () => {
  /** BACK. */
  it('is still there one step back, and is nowhere in the browser', async () => {
    await toPractices();
    await goBack();
    expect(heading()).toBe('How can we reach you?');
    expect(box('Your email address').value).toBe('ada@patient.example');
    await goBack();
    expect(box('Your full name').value).toBe(ME);
    // Only a place, and an ID that this page made up.
    expect(window.history.state).toEqual({
      form: expect.stringMatching(/^[0-9a-f-]{36}$/) as string,
      ...{ place: 2, isCorrecting: false },
    });
    expect(window.location.href).toMatch(/\/p\/red-gum-clinic$/);
    expect(document.title).not.toContain('Ada');
    expect([localStorage.length, sessionStorage.length, document.cookie]).toEqual([0, 0, '']);
  });

  it('asks before the page is left, but only once there is something to lose', async () => {
    const leave = () => {
      const event = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(event);
      return event.defaultPrevented;
    };
    await open();
    await press('Start the form');
    expect(leave()).toBe(false);
    await press('For me');
    expect(leave()).toBe(true);
    await press('Clear everything');
    await press('Yes, clear everything');
    expect(leave()).toBe(false);
  });

  it('is gone after "Clear everything", also for the Back button', async () => {
    await toPractices();
    await press('Clear everything');
    expect(screen.getByRole('dialog').textContent).toContain('Clear everything that you typed?');
    await press('No, go back to the form');
    expect(heading()).toBe('Your old practice');
    await press('Clear everything');
    await press('Yes, clear everything');
    expect(heading()).toBe('Red Gum Clinic');
    await goBack();
    expect(heading()).toBe('Red Gum Clinic');
    await press('Start the form');
    await press('For me');
    expect(box('Your full name').value).toBe('');
  });

  /** IDLE. */
  it('is gone after the time of the visit, before anybody touches the page', async () => {
    await toPractices();
    await pass(10 * MINUTE + 1000);
    expect(heading()).toBe('Red Gum Clinic');
    await press('Start the form');
    await press('For me');
    expect(box('Your full name').value).toBe('');
  });

  /** IDLE: the server ended the visit, and the page only hears of it. */
  it('is gone when the server has begun another visit', async () => {
    await toPractices();
    await pass(MINUTE);
    answers[STAY] = json({ ...SAYS, visit: '0190c1a0-0000-7000-8000-0000000000b2' });
    fireEvent.pointerDown(document.body);
    await pass(0);
    expect(heading()).toBe('Red Gum Clinic');
  });

  /** TWO_TABS: another window has a newer secret for the same visit. */
  it('stays when the same visit has another secret', async () => {
    await toPractices();
    answers[SEARCH] = () => {
      answers[SEARCH] = json(few([HILL]));
      return NONE();
    };
    await look('hill');
    expect(lines()).toHaveLength(2);
    expect(sent(STAY)).toHaveLength(1);
  });

  /** OFF_MEANWHILE. */
  it('is gone once the practice switched its page off', async () => {
    await toPractices();
    answers[SEARCH] = answers[STAY] = answers[OPEN] = NONE;
    await look('hill');
    expect(heading()).toBe("This page isn't available");
  });

  it('is gone from a page that the Back button brings back', async () => {
    await toPractices();
    const event = new Event('pageshow');
    Object.defineProperty(event, 'persisted', { value: true });
    fireEvent(window, event);
    await pass(0);
    expect(heading()).toBe('Red Gum Clinic');
  });

  it('is gone before the browser can put the page away', async () => {
    await toPractices();
    fireEvent(window, new Event('pagehide'));
    expect(heading()).toBe('Red Gum Clinic');
  });

  /** SHARED. */
  it.each(['Clear everything', 'Back'])(
    'never comes back with a late answer after "%s"',
    async (way) => {
      await toPractices();
      await look('hill');
      fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
      await press('Next');
      const come = held(CHECK);
      await press('Next');
      if (way === 'Back') {
        await goBack();
      } else {
        await press('Clear everything');
        await press('Yes, clear everything');
      }
      const before = [heading(), window.history.length, window.history.state];
      await come(Response.json(FORM));
      expect([heading(), window.history.length, window.history.state]).toEqual(before);
      expect(heading()).toBe(way === 'Back' ? 'Your old practice' : 'Red Gum Clinic');
      expect(text()).not.toContain(ME);
    },
  );

  it('never comes back with a late answer after the time of the visit', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    await pass(10 * MINUTE - 5000);
    const come = held(CHECK);
    await press('Next');
    await pass(6000);
    expect(heading()).toBe('Red Gum Clinic');
    const before = window.history.length;
    await come(Response.json(FORM));
    expect([heading(), window.history.length]).toEqual(['Red Gum Clinic', before]);
  });

  /** SHARED: a question isn't taken away by what happens behind it. */
  it('asks until somebody answers, and nothing else happens meanwhile', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    const come = held(CHECK);
    await press('Next');
    await press('Clear everything');
    await come(Response.json(FORM));
    expect(screen.getByRole('dialog')).toBeTruthy();
    expect(heading()).toBe('Is someone helping you with this form?');
    // Whatever shows another step leaves it open, too.
    await goBack();
    expect(heading()).toBe('Your old practice');
    expect(screen.getByRole('dialog')).toBeTruthy();
    await press('No, go back to the form');
    expect(screen.queryByRole('dialog')).toBeNull();
    answers[CHECK] = json(FORM);
    await press('Next');
    await press('Next');
    expect(heading()).toBe('Please check your form');
  });

  it('can be cleared from the first page too', async () => {
    await open();
    expect(screen.queryByRole('button', { name: 'Clear everything' })).toBeNull();
    await press('Start the form');
    await press('For me');
    type('Your full name', ME);
    await goBack();
    await goBack();
    expect(heading()).toBe('Red Gum Clinic');
    await press('Clear everything');
    await press('Yes, clear everything');
    expect(screen.queryByRole('button', { name: 'Clear everything' })).toBeNull();
    await press('Start the form');
    await press('For me');
    expect(box('Your full name').value).toBe('');
  });

  /** What the browser remembers of a form that is gone counts as the first page. */
  it('leaves no way into the next form through the Back button', async () => {
    await toPractices();
    await press('Clear everything');
    await press('Yes, clear everything');
    await press('Start the form');
    await press('For me');
    for (const expected of ['Who is this for?', 'Red Gum Clinic', 'Red Gum Clinic']) {
      await goBack();
      expect(heading()).toBe(expected);
    }
  });

  it('leaves no dead Back button after the browser brought the page back', async () => {
    await toPractices();
    const event = new Event('pageshow');
    Object.defineProperty(event, 'persisted', { value: true });
    fireEvent(window, event);
    await pass(0);
    await press('Start the form');
    expect(heading()).toBe('Who is this for?');
    await goBack();
    expect(heading()).toBe('Red Gum Clinic');
  });

  it('goes back from a correction to the whole form', async () => {
    await toWhole();
    await press('Correct: Your details');
    await goBack();
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK)).toHaveLength(1);
    await press('Correct: Your details');
    type('Your full name', 'Invented Cy Quill');
    await goBack();
    // What was changed is on it, as after "Save".
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK).at(-1)).toMatchObject({ name: 'Invented Cy Quill' });
    await goBack();
    expect(heading()).toBe('Your details');
    expect(screen.getByRole('button', { name: 'Save and go to the whole form' })).toBeTruthy();
  });

  it('stays at a correction that is wrong, also after the Back button', async () => {
    await toWhole();
    await press('Correct: Your details');
    type('Your full name', 'www.invented.example');
    answers[CHECK] = wrong({ field: 'NAME', fault: 'LIKE_ADDRESS' });
    await goBack();
    expect(heading()).toBe('Your details');
    expect(problemOf(box('Your full name'))).toContain('a web address');
    expect(box('Your full name').value).toBe('www.invented.example');
    // The fault can be on another step of this form, too.
    type('Your full name', 'Invented Cy Quill');
    answers[CHECK] = wrong({ field: 'EMAIL', fault: 'WRONG' });
    await goBack();
    expect(heading()).toBe('How can we reach you?');
    expect(box('Your email address').value).toBe('ada@patient.example');
    answers[CHECK] = json(FORM);
    await press('Save and go to the whole form');
    expect(heading()).toBe('Please check your form');
    expect(sent(CHECK).at(-1)).toMatchObject({ name: 'Invented Cy Quill' });
  });

  /** TWO_TABS and OFF_MEANWHILE, for the whole form. */
  it('is checked again when the same visit has another secret', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    answers[CHECK] = () => {
      answers[CHECK] = json(FORM);
      return NONE();
    };
    await press('Next');
    expect(heading()).toBe('Please check your form');
    expect(sent(STAY)).toHaveLength(1);
    expect(sent(CHECK)).toHaveLength(2);
  });

  it('is gone when the page was switched off before the check', async () => {
    await toPractices();
    await look('hill');
    fireEvent.click(screen.getByRole('option', { name: /Hill Street/ }));
    await press('Next');
    answers[CHECK] = answers[STAY] = answers[OPEN] = NONE;
    await press('Next');
    expect(heading()).toBe("This page isn't available");
    expect(text()).not.toContain(ME);
  });

  /** IDLE. */
  it('stays after the warning, when somebody is still there', async () => {
    await toPractices();
    await look('hill');
    await pass(9 * MINUTE);
    expect(screen.getByRole('dialog').textContent).toContain('less than 1 minute');
    await press("Yes, I'm still here");
    expect(screen.queryByRole('dialog')).toBeNull();
    await pass(5 * MINUTE);
    expect(heading()).toBe('Your old practice');
    expect(search().value).toBe('hill');
    await goBack();
    expect(box('Your email address').value).toBe('ada@patient.example');
  });
});

describe('the signature on the public page', () => {
  const YES = 'Yes';
  const ASKED = { minutes: 10, codesPerHour: 3 };
  const done = () => new Response(null, { status: 204 });
  const clear = () => screen.getByRole('button', { name: 'Clear everything' });
  const name = () => box('Your full name, as it is on this form');

  beforeEach(() => {
    answers[CHECK] = json({ ...FORM, question: 'Is this right?', yes: YES });
    answers[ASK] = json(ASKED);
    answers[ENTER] = done;
    answers[SIGN] = done;
  });

  async function toAddress() {
    await toWhole();
    await press('Next');
  }
  async function toCode() {
    await toAddress();
    await press('Send me a code');
  }
  async function enter(code = '123456') {
    type('6-digit code', code);
    await press('Confirm my address');
  }
  async function toSignature() {
    await toCode();
    await enter();
    await press(YES);
    fireEvent.click(screen.getByRole('radio', { name: 'Type my name' }));
    fireEvent.change(name(), { target: { value: ME } });
    fireEvent.click(screen.getByRole('checkbox'));
  }

  /** SIGNED. */
  it('comes after the code, and then nothing of the form is left', async () => {
    await toAddress();
    expect(heading()).toBe('Your email address');
    expect(text()).toContain('ada@patient.example');
    expect(text()).toContain('One address can get 3 codes an hour.');
    await press('Send me a code');
    expect(heading()).toBe('Type the code from the email');
    expect(text()).toContain('The code works for 10 minutes.');
    await enter('123 456');
    expect(heading()).toBe('Is this right?');
    await press(YES);
    expect(heading()).toBe('Your signature');
    fireEvent.click(screen.getByRole('radio', { name: 'Type my name' }));
    fireEvent.change(name(), { target: { value: ME } });
    fireEvent.click(screen.getByRole('checkbox'));
    await press('Sign');
    const { form } = sent(CHECK)[0] as { form: string };
    const email = 'ada@patient.example';
    expect(sent(ASK)).toEqual([{ form, email }]);
    expect(sent(ENTER)).toEqual([{ form, email, code: '123456' }]);
    expect(sent(SIGN)).toEqual([
      {
        ...{ details: sent(CHECK)[0], fingerprint: 'ab12', confirmed: true },
        ...{ method: 'TYPED', typedName: ME, ticked: true },
      },
    ]);
    expect(heading()).toBe('Thank you. Red Gum Clinic will check your details.');
    expect(text()).toContain('Nothing has been sent to your old practice yet.');
    expect(text()).not.toContain(ME);
    await goBack();
    expect(text()).not.toContain(ME);
  });

  /** WRONG_CODE and BLOCKED. */
  it('needs the right code', async () => {
    await toCode();
    await enter('12345');
    expect(sent(ENTER)).toEqual([]);
    answers[ENTER] = problem(422, 'wrong-code');
    await enter();
    expect(text()).toContain("That code isn't right, or it has expired.");
    answers[ENTER] = problem(429, 'page-code-blocked', { minutes: 42 });
    await enter();
    expect(text()).toContain('Try again in 42 minutes, or phone the practice on (02) 5550 1234.');
    expect(heading()).toBe('Type the code from the email');
  });

  it('says so when no code can be sent, and keeps the code box for an earlier one', async () => {
    await toCode();
    answers[ASK] = problem(429, 'page-codes-limit');
    await press('Send another code');
    expect(text()).toContain("We can't send a code at the moment.");
    answers[ASK] = json(ASKED);
    await press('Send another code');
    expect(text()).toContain('another code is on its way');
    await enter();
    expect(heading()).toBe('Is this right?');
  });

  it('leads back to a code that is on its way', async () => {
    await toCode();
    await goBack();
    expect(heading()).toBe('Your email address');
    await press('I already have a code');
    expect(heading()).toBe('Type the code from the email');
    expect(sent(ASK)).toHaveLength(1);
  });

  it('keeps a code that was asked for before somebody moved on', async () => {
    await toAddress();
    const come = held(ASK);
    await press('Send me a code');
    await goBack();
    expect(heading()).toBe('Please check your form');
    await come(Response.json(ASKED));
    expect(heading()).toBe('Please check your form');
    await press('Next');
    await press('I already have a code');
    expect(heading()).toBe('Type the code from the email');
    expect(sent(ASK)).toHaveLength(1);
  });

  /** OTHER_ADDRESS. */
  it('needs another code for another address', async () => {
    await toCode();
    await goBack();
    await press('Correct: Your email address');
    type('Your email address', 'other@patient.example');
    await press('Save and go to the whole form');
    await press('Next');
    expect(screen.queryByRole('button', { name: 'I already have a code' })).toBeNull();
    await press('Send me a code');
    expect(sent(ASK)[1]).toMatchObject({ email: 'other@patient.example' });
  });

  /** What isn't there comes as nothing, so only the code of the answer counts. */
  it('asks for a new code when the server no longer knows the address', async () => {
    answers[SIGN] = () => Response.json({ code: 'page-code-needed', form: null }, { status: 409 });
    await toSignature();
    await press('Sign');
    expect(heading()).toBe('Your email address');
    expect(text()).toContain('Please confirm your email address once more.');
  });

  /** CHANGED. */
  it('shows what came into the form, and what went', async () => {
    const before = { ...FORM, question: 'Is this right?', yes: YES, know: ['An old sentence.'] };
    answers[CHECK] = json(before);
    await toSignature();
    const form = { ...before, fingerprint: 'cd34', know: ['A new sentence.'] };
    answers[SIGN] = problem(409, 'public-form-changed', { form });
    await press('Sign');
    expect(heading()).toBe('Please check your form');
    expect(text()).toContain("so it isn't signed yet");
    const under = (title: string) =>
      screen.getByRole('heading', { name: title }).parentElement?.textContent;
    expect(under('What is new in the form')).toContain('A new sentence.');
    expect(under('What is no longer in the form')).toContain('An old sentence.');
  });

  /** TWICE. */
  it('can be sent again when nothing answered, with the same form', async () => {
    answers[SIGN] = unreachable;
    await toSignature();
    await press('Sign');
    expect(text()).toContain("We don't know whether it arrived. Press Sign again.");
    answers[SIGN] = done;
    await press('Sign');
    expect(sent(SIGN)[1]).toEqual(sent(SIGN)[0]);
    expect(heading()).toBe('Thank you. Red Gum Clinic will check your details.');
  });

  it('says that the practice has the form as it was signed first', async () => {
    answers[SIGN] = problem(409, 'public-form-signed-before', { form: null });
    await toSignature();
    await press('Sign');
    expect(heading()).toBe('Red Gum Clinic already has your form, as you signed it first.');
    expect(text()).toContain('Your later changes are not in it.');
    expect(text()).toContain('(02) 5550 1234');
    expect(text()).not.toContain(ME);
  });

  /** Whoever corrects something meanwhile must not believe that it was signed like that. */
  it('says the same to whoever corrected something while it was on its way', async () => {
    await toSignature();
    const come = held(SIGN);
    await press('Sign');
    expect(clear().getAttribute('aria-disabled')).toBe('true');
    fireEvent.click(clear());
    await pass(0);
    expect(heading()).toBe('Your signature');
    await goBack();
    await goBack();
    await goBack();
    await press('Correct: Your details');
    type('Your full name', 'Invented Cy Quill');
    await come(done());
    expect(heading()).toBe('Red Gum Clinic already has your form, as you signed it first.');
    expect(text()).not.toContain('Quill');
  });
});
