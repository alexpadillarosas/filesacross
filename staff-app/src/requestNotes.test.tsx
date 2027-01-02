import { readFileSync } from 'node:fs';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { LONGEST_NOTE } from './api/notes';
import { App } from './App';
import { forgetNotes } from './features/requests/keptNote';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import { waiting } from './testing/inventedRequests';

/** Notes on a Request (Story 5.5). */

const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const EMAIL = 'kim@clinic.example';
const ONE = `POST practices/${PRACTICE}/requests/one`;
const OPEN = `${ONE}/open`;
const ADD = `${ONE}/notes`;
const EARLIER = `${ONE}/notes/earlier`;
const DELETE = `${ONE}/notes/newest/delete`;
const LIST = `POST practices/${PRACTICE}/requests/list`;
const TEXT = '<b>They called back</b>\nTry again on Tuesday';
/** Of a Practice Admin. In Sydney it was the next day already. */
const NEWEST = /^Delete the note by .*Kim Invented.*24 December 2026/;
const OURS = nameOfPalette(LAVENDER);

type Answer = () => Response | Promise<Response>;
const problem =
  (status: number, code: string, more: object = {}): Answer =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const session =
  (role: string, more: object = {}): Answer =>
  () =>
    Response.json({
      ...{ role, state: 'SIGNED_IN', practice: PRACTICE, email: EMAIL, helpEnded: false },
      ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
      ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, timeZone: 'Australia/Sydney' },
      ...{ suspended: false, newRequestsStopped: false },
      ...more,
    });
const note = (id: string, more: object = {}) => ({
  ...{ id, author: 'Kim Invented', text: `Text of ${id}`, at: '2026-12-23T13:30:00Z' },
  ...more,
});
const request =
  (notes: object[], more: object = {}): Answer =>
  () =>
    Response.json({
      ...{ id: 'one', pack: 'pack', packVersion: 1, reference: '7KQ-4TX', status: 'CLOSED' },
      ...{ since: '2026-12-20T13:30:00Z', days: 4, patient: 'Zoë Invented', answers: [] },
      ...{ dateOfBirth: '1961-04-03', someoneElseSigns: false, canCheckPatient: false },
      ...{ notBelieved: false, missing: [], history: [], moreHistory: false, waiting },
      oldPractice: {
        ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
        ...{ phone: '0255501234', listing: 'https://a.example/', emailState: 'NOT_CONFIRMED' },
      },
      ...{
        notes,
        moreNotes: false,
        refusedToo: [],
        perhapsWrong: [],
        rounds: [],
        ended: [],
        askedFiles: [],
      },
      ...more,
    });
const saved: Answer = () => new Response(null, { status: 204 });
const unreachable: Answer = () => Promise.reject(new TypeError('Invented'));

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
async function press(name: string | RegExp) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
const part = () => {
  const heading = screen.getByRole('heading', { name: 'Notes' });
  if (!heading.parentElement) {
    throw new Error('The heading stands alone');
  }
  return within(heading.parentElement);
};
const box = () => screen.getByLabelText<HTMLTextAreaElement>('New note');
const type = (text: string) => {
  fireEvent.change(box(), { target: { value: text } });
};
const said = () =>
  part()
    .getAllByRole('alert')
    .map((one) => one.textContent)
    .join('');
const shown = () =>
  part()
    .queryAllByRole('listitem')
    .map((one) => one.querySelector('p')?.textContent);
const sent = (what: string) =>
  asked.filter((one) => one.what === what).map(({ body }) => body as Record<string, string>);
async function open(address = '/requests/one') {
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

/** By a link or the Back button, without loading the app again. */
async function go(address: string) {
  act(() => {
    window.history.pushState(null, '', address);
    window.dispatchEvent(new PopStateEvent('popstate'));
  });
  await pass(0);
}
/** Somebody comes back to this tab, so it asks who is signed in. */
async function look() {
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  await pass(0);
}
const HINT = words.note.unclear;

beforeEach(() => {
  vi.useFakeTimers();
  // Of an earlier test.
  forgetNotes();
  asked = [];
  answers = {
    'GET session': session('STAFF'),
    'GET status': () => Response.json({ status: 'RUNNING' }),
    [`GET practices/${PRACTICE}`]: () =>
      Response.json({ name: 'Invented Clinic', check: { version: 1, checked: true, changed: [] } }),
    [OPEN]: request([]),
  };
  server.mockImplementation(async (asking) => {
    const what = `${asking.method} ${asking.url.replace(/^.*\/api\/staff\//, '')}`;
    const text = await asking.text();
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

describe('notes on a Request', () => {
  it('say what they are not for, in the words of the requirements', async () => {
    await open();
    const help = document.getElementById(box().getAttribute('aria-describedby') ?? '');
    expect(help?.textContent).toBe(
      "Don't write medical details. The patient may have a right to ask for these notes.",
    );
    expect(part().getByText('There is no note yet.')).toBeTruthy();
    expect(part().queryByRole('list')).toBeNull();
  });

  it('say how long one can be, which is what the server takes', async () => {
    const api = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as {
      components: { schemas: { RequestNote: { properties: { text: { maxLength: number } } } } };
    };
    expect(LONGEST_NOTE).toBe(api.components.schemas.RequestNote.properties.text.maxLength);
    await open();
    expect(part().getByText(/2,000 characters at most/)).toBeTruthy();
  });

  it('are shown as text, with who wrote them and when', async () => {
    answers[OPEN] = request([note('newest', { text: TEXT }), note('older', { author: null })]);
    await open();
    expect(shown()).toEqual([TEXT, 'Text of older']);
    expect(document.querySelector('b')).toBeNull();
    const [first, second] = part().getAllByRole('listitem');
    // In Sydney it was the next day already.
    expect(first?.textContent).toMatch(/Kim Invented\u2069, .*24 December 2026/);
    expect(second?.textContent).toContain(words.history.actor.PERSON);
    // Staff can't delete one.
    expect(part().queryByRole('button', { name: /Delete/ })).toBeNull();
  });

  it('are saved, and then the box is empty', async () => {
    await open();
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = request([note('newest', { text: TEXT })]);
    await press('Save the note');
    expect(sent(ADD)).toEqual([
      { pressedBy: EMAIL, text: TEXT, press: expect.any(String) as string },
    ]);
    expect(box().value).toBe('');
    expect(shown()).toEqual([TEXT]);
    expect(part().getByText('The note is saved.')).toBeTruthy();

    // The same words again are another note.
    type(TEXT);
    expect(part().queryByText('The note is saved.')).toBeNull();
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(first?.press).not.toBe(second?.press);
  });

  it('are sent once at a time', async () => {
    await open();
    type(TEXT);
    answers[ADD] = () => new Promise<Response>(() => undefined);
    await press('Save the note');
    const form = box().closest('form');
    if (form) {
      fireEvent.submit(form);
    }
    await pass(0);
    expect(sent(ADD)).toHaveLength(1);
    expect(box().readOnly).toBe(true);
  });

  it.each<[string, Answer, string]>([
    ['no answer', unreachable, words.note.refused.add.failed],
    [
      'it took too long',
      problem(503, 'temporarily-unavailable'),
      words.note.refused.add['temporarily-unavailable'],
    ],
    [
      'the practice is suspended',
      problem(403, 'practice-suspended'),
      words.note.refused.add['practice-suspended'],
    ],
    ['it is gone', problem(404, 'not-found'), words.note.refused.add['not-found']],
    [
      'the session changed',
      problem(401, 'not-signed-in'),
      words.note.refused.add['session-changed'],
    ],
    [
      'there are too many',
      problem(429, 'note-limit', { nextAt: '2026-12-24T01:00:00Z' }),
      "The note isn't saved, because this Request got too many notes within 24 hours.",
    ],
  ])('keep what was typed when %s, and repeat the same press', async (_, answer, why) => {
    await open();
    type(TEXT);
    answers[ADD] = answer;
    await press('Save the note');
    expect(said()).toContain(why);
    expect(box().value).toBe(TEXT);
    // Also after a change that is taken back.
    type('Something else');
    type(TEXT);
    answers[ADD] = saved;
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(second).toEqual(first);
    expect(box().value).toBe('');
    expect(said()).toBe('');
  });

  it('are not there for somebody else who signs in afterwards', async () => {
    await open();
    type(TEXT);
    answers[ADD] = () => {
      answers['GET session'] = session('STAFF', { email: 'lee@clinic.example' });
      return problem(404, 'not-found')();
    };
    await press('Save the note');
    expect(box().value).toBe('');
    expect(document.body.textContent).not.toContain('They called back');
    cleanup();
    // Nor for the first one, because somebody else was signed in here since.
    answers['GET session'] = session('STAFF');
    await open();
    expect(box().value).toBe('');
  });

  it('get another press for another text', async () => {
    await open();
    type(TEXT);
    answers[ADD] = unreachable;
    await press('Save the note');
    type(`${TEXT}!`);
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(first?.press).not.toBe(second?.press);
  });

  it.each([
    ['MISSING', words.note.wrong.MISSING],
    ['TOO_LONG', 'This is too long. Use 2,000 characters at most.'],
  ])('say at the box what is wrong: %s', async (why, text) => {
    await open();
    type('  ');
    answers[ADD] = problem(422, 'note-wrong', { why, most: 2000 });
    await press('Save the note');
    expect(box().getAttribute('aria-invalid')).toBe('true');
    expect(part().getByText(text)).toBeTruthy();
    expect(document.activeElement).toBe(box());
    expect(box().value).toBe('  ');
    type('Words');
    expect(box().getAttribute('aria-invalid')).toBe('false');
  });

  it('can be saved as a new one after a Practice Admin deleted it', async () => {
    await open();
    type(TEXT);
    answers[ADD] = problem(409, 'note-deleted');
    await press('Save the note');
    expect(said()).toBe(words.note.refused.add['note-deleted']);
    expect(box().value).toBe(TEXT);
    answers[ADD] = saved;
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(first?.press).not.toBe(second?.press);
  });

  it('say when the page could not be loaded after one was saved', async () => {
    await open();
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = unreachable;
    await press('Save the note');
    expect(part().getByText('The note is saved.')).toBeTruthy();
    expect(said()).toBe(words.note.notLoaded);
    answers[OPEN] = request([note('newest', { text: TEXT })]);
    await press('Try again');
    expect(shown()).toEqual([TEXT]);
    expect(said()).toBe('');
  });

  it('come in parts', async () => {
    answers[OPEN] = request([note('newest'), note('older')], { moreNotes: true });
    await open();
    answers[EARLIER] = () => Response.json({ notes: [note('oldest')], moreNotes: false });
    await press('Show earlier notes');
    expect(sent(EARLIER)).toEqual([
      { page: expect.any(String) as string, openedBy: EMAIL, before: 'older' },
    ]);
    expect(shown()).toEqual(['Text of newest', 'Text of older', 'Text of oldest']);
    expect(document.activeElement?.id).toBe('oldest');
    expect(screen.queryByRole('button', { name: 'Show earlier notes' })).toBeNull();
  });
});

describe('a note that somebody began', () => {
  it('is there again after another page, with no message', async () => {
    await open();
    type(TEXT);
    await go('/');
    expect(document.body.textContent).not.toContain('They called back');
    await go('/requests/one');
    expect(box().value).toBe(TEXT);
    expect(said()).toBe('');
    expect(part().queryByText(HINT)).toBeNull();

    // Once it is empty or saved, there is nothing to keep.
    type('');
    await go('/');
    await go('/requests/one');
    expect(box().value).toBe('');
    type(TEXT);
    answers[ADD] = saved;
    await press('Save the note');
    await go('/');
    await go('/requests/one');
    expect(box().value).toBe('');
  });

  it('is only at its own Request', async () => {
    answers[OPEN.replace('/one/', '/two/')] = request([], { id: 'two' });
    await open();
    type(TEXT);
    await go('/requests/two');
    expect(box().value).toBe('');
    type('About the other one');
    await go('/requests/one');
    expect(box().value).toBe(TEXT);
    await go('/requests/two');
    expect(box().value).toBe('About the other one');
  });

  it('is in no storage of the browser', async () => {
    await open();
    type(TEXT);
    const stored = [localStorage, sessionStorage].flatMap((one) =>
      Object.keys(one).map((key) => one.getItem(key)),
    );
    expect(stored.join()).not.toContain('They called back');
  });

  it.each<[string, Answer]>([
    ['ended', problem(401, 'not-signed-in')],
    ['is of a suspended practice', session('STAFF', { suspended: true })],
  ])('is there again after the session %s, and the same person is back', async (_, answer) => {
    await open();
    type(TEXT);
    answers['GET session'] = answer;
    await look();
    expect(document.body.textContent).not.toContain('They called back');
    expect(screen.queryByLabelText('New note')).toBeNull();
    answers['GET session'] = session('STAFF');
    await look();
    expect(box().value).toBe(TEXT);
    // No save was refused.
    expect(said()).toBe('');
  });

  it('is there again when the Request could not be shown for a while', async () => {
    await open();
    type(TEXT);
    answers[ADD] = unreachable;
    answers[OPEN] = problem(429, 'opening-limit', { nextAt: '2026-12-24T01:00:00Z' });
    await press('Save the note');
    expect(screen.queryByLabelText('New note')).toBeNull();
    answers[OPEN] = request([]);
    await go('/');
    await go('/requests/one');
    expect(box().value).toBe(TEXT);
    expect(part().getByText(HINT)).toBeTruthy();
    answers[ADD] = saved;
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(second).toEqual(first);
  });

  it('is gone once somebody signs out', async () => {
    await open();
    type(TEXT);
    await go('/');
    answers['DELETE session'] = saved;
    await press('Sign out');
    await look();
    await go('/requests/one');
    expect(box().value).toBe('');
  });

  it('is gone once somebody else is signed in, also without a Request', async () => {
    await open();
    type(TEXT);
    await go('/');
    answers['GET session'] = session('STAFF', { email: 'lee@clinic.example' });
    await look();
    answers['GET session'] = session('STAFF');
    await look();
    await go('/requests/one');
    expect(box().value).toBe('');
  });

  it('is saved once when somebody leaves before the answer', async () => {
    await open();
    type(TEXT);
    let answer: (response: Response) => void = () => undefined;
    answers[ADD] = () =>
      new Promise((resolve) => {
        answer = resolve;
      });
    await press('Save the note');
    await go('/');
    await go('/requests/one');
    // Nobody knows yet, and the same press goes on.
    expect(box().value).toBe(TEXT);
    expect(part().getByText(HINT)).toBeTruthy();
    answer(new Response(null, { status: 204 }));
    await pass(0);
    await go('/');
    await go('/requests/one');
    expect(box().value).toBe('');
  });
});

describe('a note that may be saved', () => {
  it('is in the list when it is, and the hint stays until the next try', async () => {
    await open();
    type(TEXT);
    answers[ADD] = unreachable;
    answers[OPEN] = request([note('newest', { text: TEXT })]);
    await press('Save the note');
    expect(shown()).toEqual([TEXT]);
    expect(said()).toBe(`${words.note.refused.add.failed} ${HINT}`);
    expect(box().value).toBe(TEXT);

    type('Another text');
    expect(said()).toBe('');
    expect(part().getByText(HINT)).toBeTruthy();
    answers[ADD] = saved;
    await press('Save the note');
    expect(part().queryByText(HINT)).toBeNull();
  });

  it.each<[string, Answer]>([
    ['the session changed', problem(401, 'not-signed-in')],
    ['it took too long', problem(503, 'temporarily-unavailable')],
  ])('is never called "not saved" when %s at the next try', async (_, answer) => {
    await open();
    type(TEXT);
    answers[ADD] = unreachable;
    await press('Save the note');
    answers[ADD] = answer;
    await press('Save the note');
    expect(said()).toBe(`${words.note.refused.add.failed} ${HINT}`);
    expect(box().value).toBe(TEXT);
  });

  it('has the same press with other blanks around it', async () => {
    await open();
    type(TEXT);
    answers[ADD] = unreachable;
    await press('Save the note');
    type(`  ${TEXT} \n`);
    await press('Save the note');
    const [first, second] = sent(ADD);
    expect(second?.press).toBe(first?.press);
  });
});

it.each<[string, Answer]>([
  ['limit', problem(429, 'note-limit', { nextAt: '2026-12-24T01:00:00Z' })],
  ['note-deleted', problem(409, 'note-deleted')],
  ['session-changed', problem(401, 'not-signed-in')],
  ['temporarily-unavailable', problem(503, 'temporarily-unavailable')],
])('no message about %s stands under another text', async (_, answer) => {
  await open();
  type(TEXT);
  answers[ADD] = answer;
  await press('Save the note');
  expect(said()).not.toBe('');
  type('Another text');
  expect(said()).toBe('');
});

it('a page that could not be loaded again says so whatever somebody types', async () => {
  await open();
  type(TEXT);
  answers[ADD] = saved;
  answers[OPEN] = unreachable;
  await press('Save the note');
  type('More');
  expect(said()).toBe(words.note.notLoaded);
  answers[OPEN] = request([note('newest')]);
  await press('Try again');
  expect(said()).toBe('');
  expect(box().value).toBe('More');
});

describe('earlier notes that are open', () => {
  const open3 = async (role = 'STAFF') => {
    answers['GET session'] = session(role);
    answers[OPEN] = request([note('newest'), note('older')], { moreNotes: true });
    await open();
    answers[EARLIER] = () =>
      Response.json({ notes: [note('oldest'), note('first')], moreNotes: true });
    await press('Show earlier notes');
  };

  it('stay when a new one comes, and it goes on after them', async () => {
    await open3();
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = request([note('new'), note('newest')], { moreNotes: true });
    await press('Save the note');
    expect(shown()).toEqual(
      ['new', 'newest', 'older', 'oldest', 'first'].map((id) => `Text of ${id}`),
    );
    answers[EARLIER] = () => Response.json({ notes: [note('very-first')], moreNotes: false });
    await press('Show earlier notes');
    expect(sent(EARLIER).at(-1)?.before).toBe('first');
    expect(document.activeElement?.id).toBe('very-first');
    expect(shown()).toHaveLength(6);
  });

  it('go when they are newer than the end of the new part and not in it', async () => {
    await open3();
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = request([note('new'), note('older')], { moreNotes: true });
    await press('Save the note');
    expect(shown()).toEqual(['new', 'older', 'oldest', 'first'].map((id) => `Text of ${id}`));
  });

  it('go when so many are new that nobody knows what is between', async () => {
    await open3();
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = request([note('new'), note('new-too')], { moreNotes: true });
    await press('Save the note');
    expect(shown()).toEqual(['Text of new', 'Text of new-too']);
    await press('Show earlier notes');
    expect(sent(EARLIER).at(-1)?.before).toBe('new-too');
  });

  it('can be deleted, and the others stay', async () => {
    await open3('PRACTICE_ADMIN');
    const [, , button] = part().getAllByRole('button', { name: /^Delete the note by/ });
    if (button) {
      fireEvent.click(button);
    }
    answers[`${ONE}/notes/oldest/delete`] = saved;
    await press('Delete this note');
    expect(shown()).toEqual(['newest', 'older', 'first'].map((id) => `Text of ${id}`));
    expect(document.activeElement?.textContent).toBe('The note is deleted.');
  });

  it('keep an open question and what has the focus', async () => {
    await open3('PRACTICE_ADMIN');
    const [, , , button] = part().getAllByRole('button', { name: /^Delete the note by/ });
    if (button) {
      fireEvent.click(button);
    }
    const question = document.activeElement;
    expect(question?.textContent).toBe('Delete this note for good?');
    type(TEXT);
    answers[ADD] = saved;
    answers[OPEN] = request([note('new'), note('newest')], { moreNotes: true });
    await press('Save the note');
    expect(shown()).toHaveLength(5);
    expect(document.activeElement).toBe(question);
    expect(question?.isConnected).toBe(true);
  });
});

describe('a Practice Admin', () => {
  beforeEach(() => {
    answers['GET session'] = session('PRACTICE_ADMIN');
    answers[OPEN] = request([note('newest'), note('older', { at: '2026-12-22T01:00:00Z' })]);
  });

  it('is asked before a note is deleted, and can keep it', async () => {
    await open();
    await press(NEWEST);
    expect(document.activeElement?.textContent).toBe('Delete this note for good?');
    expect(part().getByText(words.note.askHelp)).toBeTruthy();
    await press('Keep it');
    expect(document.activeElement?.textContent).toMatch(NEWEST);
    expect(sent(DELETE)).toEqual([]);
  });

  it('deletes one, which is gone also when the page cannot be loaded', async () => {
    await open();
    await press(NEWEST);
    answers[DELETE] = saved;
    answers[OPEN] = unreachable;
    await press('Delete this note');
    expect(sent(DELETE)).toEqual([{ pressedBy: EMAIL }]);
    expect(shown()).toEqual(['Text of older']);
    expect(document.activeElement?.textContent).toBe('The note is deleted.');
    expect(said()).toBe(words.note.notLoaded);
    answers[OPEN] = request([note('older')]);
    await press('Try again');
    expect(shown()).toEqual(['Text of older']);
  });

  it('hears of each one, also when both questions are open before the first is deleted', async () => {
    await open();
    for (const button of part().getAllByRole('button', { name: /^Delete the note by/ })) {
      fireEvent.click(button);
    }
    for (const id of ['newest', 'older']) {
      answers[`${ONE}/notes/${id}/delete`] = saved;
      const [button] = part().getAllByRole('button', { name: 'Delete this note' });
      if (button) {
        button.focus();
        fireEvent.click(button);
      }
      await pass(0);
      expect(document.activeElement?.textContent).toBe('The note is deleted.');
    }
    expect(shown()).toEqual([]);
  });

  it('can tell two of the same minute from each other', async () => {
    answers[OPEN] = request([note('newest'), note('older')]);
    await open();
    const buttons = part().getAllByRole('button', { name: NEWEST });
    const described = (element: Element | null | undefined) =>
      document.getElementById(element?.getAttribute('aria-describedby') ?? '')?.textContent;
    expect(buttons.map(described)).toEqual(['Text of newest', 'Text of older']);
    const [first] = buttons;
    if (first) {
      fireEvent.click(first);
    }
    expect(described(document.activeElement)).toBe('Text of newest');
  });

  it('sees whether a note is gone after no answer came', async () => {
    await open();
    await press(NEWEST);
    answers[DELETE] = unreachable;
    answers[OPEN] = request([note('older')]);
    await press('Delete this note');
    expect(shown()).toEqual(['Text of older']);
    expect(document.activeElement?.textContent).toBe('The note is deleted.');
  });

  it('gets the page again when the note was not found', async () => {
    await open();
    await press(NEWEST);
    answers[DELETE] = problem(404, 'not-found');
    const before = sent(OPEN).length;
    await press('Delete this note');
    expect(sent(OPEN)).toHaveLength(before + 1);
    expect(said()).toBe(words.note.refused.delete['not-found']);
  });

  it('who has another role since deletes nothing, and the note is still there', async () => {
    await open();
    await press(NEWEST);
    answers[DELETE] = () => {
      answers['GET session'] = session('STAFF');
      return problem(403, 'not-allowed')();
    };
    await press('Delete this note');
    expect(shown()).toHaveLength(2);
    expect(part().queryByRole('button', { name: /Delete/ })).toBeNull();
  });

  it.each<[string, Answer, string]>([
    ['no answer', unreachable, words.note.refused.delete.failed],
    [
      'too long',
      problem(503, 'temporarily-unavailable'),
      words.note.refused.delete['temporarily-unavailable'],
    ],
    [
      'suspended',
      problem(403, 'practice-suspended'),
      words.note.refused.delete['practice-suspended'],
    ],
  ])('learns why it is still there: %s', async (_, answer, why) => {
    await open();
    await press(NEWEST);
    answers[DELETE] = answer;
    await press('Delete this note');
    expect(said()).toBe(why);
    expect(document.activeElement?.textContent).toBe(why);
    expect(shown()).toHaveLength(2);
    answers[DELETE] = saved;
    answers[OPEN] = request([note('older')]);
    await press('Delete this note');
    expect(shown()).toEqual(['Text of older']);
  });
});

it('the list says which Request has notes, and no word of them', async () => {
  const row = (id: string, hasNotes: boolean) => ({
    ...{ id, reference: '7KQ-4TX', patient: `Zoë ${id}`, status: 'SENT', days: 4, hasNotes },
    ...{ oldPractice: { name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' } },
    ...{ since: '2026-12-20T13:30:00Z', aboutToLeave: false, locked: false, onHold: false },
  });
  answers[`GET practices/${PRACTICE}`] = () =>
    Response.json({ name: 'Invented Clinic', check: { version: 1, checked: true, changed: [] } });
  answers[LIST] = () => Response.json({ requests: [row('a', true), row('b', false)] });
  await open('/requests');
  const [first, second] = screen.getAllByRole('listitem').map((one) => one.textContent);
  expect(first).toContain('Has notes');
  expect(second).not.toContain('Has notes');
});
