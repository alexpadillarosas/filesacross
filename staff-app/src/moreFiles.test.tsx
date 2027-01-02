import { act, cleanup, fireEvent, render } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { forgetNotes } from './features/requests/keptNote';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  EMAIL,
  json,
  MORE_FILES,
  OPEN_ONE,
  PRACTICE,
  problem,
  requestIn,
  ROUND,
  saved,
  type Answer,
  type Situation,
} from './testing/inventedRequests';

/** "Ask for more files" on the page of a Request (Story 4.9). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const AT = '2026-12-24T01:00:00Z';
const SINCE = '2026-12-20T13:30:00Z';
const ASK = `POST practices/${PRACTICE}/requests/one/more-files`;
const ASK_BUTTON = 'Ask for more files';
const TITLE = 'Ask Harbour Medical for more files';
const MESSAGE = 'Page 2 for <b>Quokka</b>';
const DONE = 'Harbour Medical was asked for more files. The Request waits for them now.';
const asking = (more: object = {}) => ({
  askedFiles: [
    {
      ...{ id: 'asked-1', press: 'press-1', by: 'Lee Clinic', at: AT, message: MESSAGE },
      ...{ open: true, ...more },
    },
  ],
});

let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const plain = (text: string | null | undefined) => (text ?? '').replaceAll(/[\u2068\u2069]/g, '');
const text = () => plain(document.body.textContent);
const button = (name: string) =>
  [...document.querySelectorAll('button')].find((one) => plain(one.textContent).trim() === name);
async function press(name: string) {
  const one = button(name);
  if (!one) {
    throw new Error(`There is no button "${name}"`);
  }
  one.focus();
  fireEvent.click(one);
  await pass();
}
const field = () =>
  [...document.querySelectorAll('label')].find(
    (one) => plain(one.textContent).trim() === 'What is missing?',
  )?.control as HTMLTextAreaElement | undefined;
async function write(value: string) {
  const one = field();
  if (!one) {
    throw new Error('There is no field');
  }
  fireEvent.change(one, { target: { value } });
  await pass();
}
const headings = () =>
  [...document.querySelectorAll('h1, h2, h3')].map((one) => plain(one.textContent));
const alerts = () =>
  [...document.querySelectorAll('[role=alert]')].map((one) => plain(one.textContent)).join('');
const presses = () =>
  asked.filter(({ what }) => what === ASK).map(({ body }) => body as Record<string, string>);

async function open(more: object = {}, situation: Situation = 'toAskForMore') {
  answers = { ...answersIn(situation), ...answers };
  answers[OPEN_ONE] = json(requestIn(situation, more));
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
}
/** What the page gets when it asks for the Request again. */
const later = (situation: Situation, more: object = {}) => {
  answers[OPEN_ONE] = json(requestIn(situation, more));
};
/** As the server knows it once it has the press that was made here. */
const withOwn = (situation: Situation, more: object = {}, asked: object = {}) => {
  answers[OPEN_ONE] = (request) =>
    json(requestIn(situation, { ...asking({ press: presses()[0]?.press, ...asked }), ...more }))(
      request,
    );
};
async function openForm(more: object = {}, situation?: Situation) {
  await open(more, situation);
  await press(ASK_BUTTON);
}

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  forgetNotes();
  forgetMap();
  window.history.replaceState(null, '', '/requests/one');
  answers = { [ASK]: saved };
  asked = [];
  vi.stubGlobal('matchMedia', () => ({
    ...{ matches: true, addEventListener: vi.fn(), removeEventListener: vi.fn() },
  }));
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe = vi.fn();
      disconnect = vi.fn();
    },
  );
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    asked.push({ what, body: request.method === 'GET' ? null : await request.clone().json() });
    const answer = answers[what] ?? answers[what.split('?')[0] ?? ''];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer(request);
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('before anybody asks', () => {
  it('says what will happen, and sends what the page showed', async () => {
    await open();
    expect(headings()).not.toContain(TITLE);
    await press(ASK_BUTTON);
    expect(plain(document.activeElement?.textContent)).toBe(TITLE);
    expect(presses()).toHaveLength(0);
    for (const sentence of [
      'What is missing?',
      "Harbour Medical sees this only after entering a code. It isn't in the email.",
      'We email a new link to records@old.example now. The old link stops working.',
      'Confirmed by phone on2 November 2026',
      "You can go on downloading the files that are here. You can confirm that they're Quokka Inventedson's only after new files arrive.",
      "They're deleted on 20 January 2027 if nobody has confirmed them by then.",
    ]) {
      expect(text()).toContain(sentence);
    }
    // What stands around it isn't counted, so it isn't sent.
    await write(`\n  ${' '.repeat(20_000)}${MESSAGE}\n`);
    later('sent', { rounds: [ROUND], ...asking() });
    await press('Send');
    expect(presses()).toEqual([
      {
        ...{ status: 'RECEIVED', since: SINCE, newest: 'round-1', address: 'records@old.example' },
        ...{ pressedBy: EMAIL, message: MESSAGE, press: expect.any(String) as string },
      },
    ]);
    expect(text()).toContain(DONE);
    expect(headings()).not.toContain(TITLE);
    expect(text()).toContain(`Lee Clinic asked for more files on`);
    expect(text()).toContain(MESSAGE);
  });

  it('with files of two days it says that each has its own', async () => {
    await openForm({ rounds: [{ ...ROUND, id: 'round-2', round: 2, files: [] }, ROUND] });
    // The newer one has nothing left that could be downloaded.
    expect(text()).toContain("They're deleted on 20 January 2027");
    cleanup();
    await openForm({ rounds: [{ ...ROUND, id: 'round-2', round: 2 }, ROUND] });
    expect(text()).toContain(
      'Each file is deleted on the day shown for it if nobody has confirmed it by then.',
    );
  });

  it.each(['notCollected', 'complete'] as const)('is there when %s', async (situation) => {
    await openForm({ moreFiles: { ...MORE_FILES, newest: undefined } }, situation);
    await write('Everything');
    expect(text()).not.toContain('You can go on downloading');
    later('sent', asking());
    await press('Send');
    expect(presses()[0]).not.toHaveProperty('newest');
    expect(presses()[0]).not.toHaveProperty('asked');
    expect(text()).toContain(DONE);
  });

  it('says what was asked for the last time', async () => {
    const [last] = asking({ open: false }).askedFiles;
    const askedFiles = [{ ...last, id: 'later' }, last];
    await openForm({ moreFiles: MORE_FILES, askedFiles }, 'complete');
    await write('Everything');
    await press('Send');
    expect(presses()[0]).toMatchObject({ since: SINCE, asked: 'later' });
  });

  it('isn’t there when nobody can ask', async () => {
    await open({}, 'sent');
    expect(button(ASK_BUTTON)).toBeUndefined();
  });

  it('goes away with "Go back", and nothing that was typed is left', async () => {
    await openForm();
    await write(MESSAGE);
    await press('Go back');
    expect(headings()).not.toContain(TITLE);
    expect(plain(document.activeElement?.textContent)).toBe(ASK_BUTTON);
    await press(ASK_BUTTON);
    expect(field()?.value).toBe('');
    expect(JSON.stringify([localStorage, sessionStorage])).not.toContain('Page 2');
  });
});

describe('when something is in the way', () => {
  it('says what to do first, and has no field', async () => {
    await openForm({ moreFiles: { newest: 'round-1', missing: ['PATIENT_CHECK'] } });
    expect(field()).toBeUndefined();
    expect(button('Send')).toBeUndefined();
    expect(button('Go back')).toBeDefined();
  });

  it('lets somebody record the check that is missing, also once it is complete', async () => {
    const check = `POST practices/${PRACTICE}/signing-packs/pack/patient-check`;
    answers[check] = json({ version: 1, state: 'RECORDED', kind: 'MATCHED', by: 'Robin', at: AT });
    await openForm(
      {
        ...{ patientCheck: undefined, canCheckPatient: true },
        moreFiles: { ...MORE_FILES, missing: ['PATIENT_CHECK'] },
      },
      'complete',
    );
    expect(field()).toBeUndefined();
    for (const [label, value] of [
      [words.patientCheck.field, 'MATCHED'],
      [words.patientCheck.known, 'yes'],
    ] as const) {
      const one = [...document.querySelectorAll('label')].find(
        (its) => plain(its.textContent).trim() === label,
      )?.control;
      fireEvent.change(one ?? document.body, { target: { value } });
      await pass();
    }
    // The page is loaded again and gets no answer yet, so it goes on with what it heard.
    answers[OPEN_ONE] = () => new Promise(() => undefined);
    await press(words.patientCheck.record);
    expect(field()).toBeDefined();
    expect(button('Correct the check')).toBeUndefined();
  });

  it('keeps what was typed while it is settled', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = problem(409, 'request-not-ready');
    later('toAskForMore', { moreFiles: { newest: 'round-1', missing: ['ADDRESS'] } });
    await press('Send');
    expect(alerts()).not.toBe('');
    expect(field()?.value).toBe(MESSAGE);
    expect(button('Send')).toBeUndefined();
  });

  it.each([
    ['message-missing', 'Write what is missing.'],
    ['message-too-long', 'Please use at most 1,000 characters. You have 24.'],
  ])('says at the field what is wrong: %s', async (code, sentence) => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = problem(422, code);
    await press('Send');
    expect(text()).toContain(sentence);
    expect(field()?.getAttribute('aria-invalid')).toBe('true');
    await write('Page 3');
    expect(text()).not.toContain(sentence);
  });

  it('shows newer files first, and asks with them afterwards', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = problem(409, 'files-changed');
    later('toAskForMore', {
      rounds: [{ ...ROUND, id: 'round-2', round: 2 }, ROUND],
      moreFiles: { ...MORE_FILES, newest: 'round-2' },
    });
    await press('Send');
    expect(alerts()).toContain(
      'Nothing was sent, because new files have arrived. Look at them first. What you wrote is still here.',
    );
    expect(field()?.value).toBe(MESSAGE);
    answers[ASK] = saved;
    await press('Send');
    expect(presses().map(({ newest }) => newest)).toEqual(['round-1', 'round-2']);
  });

  it('shows the address that counts now', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = problem(409, 'address-changed');
    later('toAskForMore', { moreFiles: { ...MORE_FILES, address: 'new@old.example' } });
    await press('Send');
    expect(text()).toContain('We email a new link to new@old.example now.');
    expect(field()?.value).toBe(MESSAGE);
  });

  it('says from when it can be sent again', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = problem(429, 'sending-limit', { nextAt: '2026-12-25T01:00:00Z' });
    await press('Send');
    expect(alerts()).not.toBe('');
    expect(field()?.value).toBe(MESSAGE);
  });
});

describe('twice', () => {
  it('a lost answer is asked for with the same press', async () => {
    await openForm();
    await write(MESSAGE);
    let times = 0;
    answers[ASK] = (request) => {
      times++;
      return times === 1 ? Promise.reject(new TypeError('failed')) : saved(request);
    };
    later('sent', asking());
    await press('Send');
    expect(presses()).toHaveLength(2);
    expect(presses()[0]).toEqual(presses()[1]);
    expect(text()).toContain(DONE);
  });

  it('once the page shows it, a lost answer is no failure', async () => {
    await openForm();
    await write(`Page  2\n\n\nfor Quokka\n`);
    answers[ASK] = () => Promise.reject(new TypeError('failed'));
    // The server tidies what somebody types, so the words aren't the same.
    withOwn('sent', {}, { message: 'Page 2\n\nfor Quokka' });
    await press('Send');
    expect(text()).toContain(DONE);
    expect(headings()).not.toContain(TITLE);
  });

  it('a colleague who asked for the same isn’t taken for the own press', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = () => Promise.reject(new TypeError('failed'));
    later('sent', asking());
    await press('Send');
    expect(text()).not.toContain(DONE);
    expect(alerts()).toContain('We can’t say'.replace('’', "'"));
  });

  it('without any answer it says so, and the next press is the same one', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = () => Promise.reject(new TypeError('failed'));
    await press('Send');
    expect(alerts()).not.toBe('');
    expect(field()?.value).toBe(MESSAGE);
    answers[ASK] = saved;
    await press('Send');
    expect(new Set(presses().map((one) => one.press)).size).toBe(1);
  });

  it('other words are another press', async () => {
    await openForm();
    await write(MESSAGE);
    answers[ASK] = () => Promise.reject(new TypeError('failed'));
    await press('Send');
    await write('Page 3');
    await press('Send');
    expect(new Set(presses().map((one) => one.press)).size).toBe(2);
  });

  it('a colleague was faster: their message is there, and the own one isn’t lost', async () => {
    await openForm();
    await write('My own words');
    answers[ASK] = problem(409, 'request-changed');
    later('sent', { rounds: [ROUND], ...asking() });
    await press('Send');
    expect(alerts()).not.toBe('');
    expect(text()).toContain(MESSAGE);
    expect(field()?.value).toBe('My own words');
    expect(button('Send')).toBeUndefined();
    await press('Go back');
    expect(field()).toBeUndefined();
  });
});

describe('what was asked for', () => {
  it('stays after the files came, folded away', async () => {
    await open({
      askedFiles: [
        { id: 'asked-2', press: 'press-2', at: AT, message: 'The second', open: false },
        ...asking({ open: false }).askedFiles,
      ],
    });
    const folded = document.querySelector('details');
    expect(plain(folded?.querySelector('summary')?.textContent)).toBe('2 earlier messages');
    expect(folded?.open).toBe(false);
    expect(plain(folded?.textContent)).toMatch(/More files were asked for on .+The second/);
    // What somebody typed is text.
    expect(folded?.querySelector('b')).toBeNull();
  });

  it('goes when the names are hidden, with what was typed', async () => {
    window.history.replaceState(null, '', '/map/one');
    await openForm(asking({ open: false }));
    await write('The blood test');
    await press('Hide names');
    // As everything else about the Patient, it stays where it is and nobody sees it.
    const shown = [...document.querySelectorAll('p')].filter((one) => one.textContent === MESSAGE);
    expect(shown).toHaveLength(1);
    expect(shown[0]?.closest('[hidden]')).not.toBeNull();
    // What somebody had only begun to write is gone.
    expect(document.body.innerHTML).not.toContain('The blood test');
    expect(field()?.value).toBe('');
  });

  it.each([
    ['files-changed', 'Nothing was sent, because new files have arrived. Look at them first.'],
    ['address-changed', 'Nothing was sent, because the Old Practice has another confirmed'],
    ['message-too-long', 'You have 24.'],
  ])('a refusal isn’t lost when the names are hidden meanwhile: %s', async (code, sentence) => {
    window.history.replaceState(null, '', '/map/one');
    await openForm();
    await write(MESSAGE);
    let give: (() => void) | undefined;
    answers[ASK] = (request) =>
      new Promise((resolve) => {
        give = () => {
          resolve(problem(code.startsWith('message') ? 422 : 409, code)(request));
        };
      });
    await press('Send');
    await press('Hide names');
    expect(document.body.innerHTML).not.toContain('Page 2');
    give?.();
    await pass();
    await press('Hide names');
    expect(text()).toContain(sentence);
    expect(text()).not.toContain('What you wrote is still here.');
    expect(headings()).toContain(TITLE);
  });
});

describe('afterwards', () => {
  const INCOMPLETE = { ...ROUND, leftOut: [{ why: 'VIRUS', count: 1 }] };
  /** The second button stands beside what is missing. */
  async function pressBeside() {
    const both = [...document.querySelectorAll('button')].filter(
      (one) => one.textContent === ASK_BUTTON,
    );
    expect(both).toHaveLength(2);
    fireEvent.click(both[0] ?? document.body);
    await pass();
  }

  it('the button beside what is missing opens the same form, and the focus comes back', async () => {
    await open({ rounds: [INCOMPLETE] });
    for (let times = 0; times < 2; times++) {
      await pressBeside();
      expect(headings()).toContain(TITLE);
      expect(plain(document.activeElement?.textContent)).toBe(TITLE);
      await press('Go back');
      expect(document.activeElement?.textContent).toBe(ASK_BUTTON);
    }
  });

  it.each(['RECEIVED', 'CLOSED', 'BEING_CHECKED'])(
    'nobody reads that the Request waits once it is %s',
    async (status) => {
      await openForm();
      await write(MESSAGE);
      answers[OPEN_ONE] = () => Promise.reject(new TypeError('failed'));
      await press('Send');
      expect(text()).toContain(DONE);
      withOwn('sent', { status }, { open: status !== 'RECEIVED' });
      await press('Try again');
      expect(text()).toContain(MESSAGE);
      expect(text()).not.toContain(DONE);
    },
  );

  it('nor above the form for the next time', async () => {
    await openForm();
    await write(MESSAGE);
    later('toAskForMore', { rounds: [INCOMPLETE] });
    await press('Send');
    expect(text()).toContain(DONE);
    await pressBeside();
    expect(headings()).toContain(TITLE);
    expect(text()).not.toContain(DONE);
  });
});

describe('before "Send"', () => {
  it('warns of another open Request to the same Old Practice', async () => {
    await openForm({
      moreFiles: {
        ...MORE_FILES,
        others: [{ id: 'other', reference: '8ML-2RS', preparedAt: AT }],
      },
    });
    expect(text()).toContain('This patient has another open Request to the same Old Practice.');
    expect(
      [...document.querySelectorAll('a')].find(({ textContent }) =>
        textContent.startsWith('8ML-2RS'),
      )?.pathname,
    ).toBe('/requests/other');
  });

  it.each([true, false])('says when nobody can open it again: %s', async (lastTime) => {
    await openForm({ moreFiles: { ...MORE_FILES, lastTime } });
    const sentence =
      'If nothing arrives, this Request is closed in the end, and nobody can open it again, because its signature will be too old by then.';
    expect(text().includes(sentence)).toBe(lastTime);
  });

  it('what was typed is marked, so that nobody loses it by closing the panel', async () => {
    await openForm();
    expect(document.querySelector('[data-unsaved]')).toBeNull();
    await write(MESSAGE);
    expect(document.querySelector('[data-unsaved]')).toBe(field());
  });
});

describe('what its sender said', () => {
  const sent = (at: string, id: string, sentAs: string) => ({
    ...{ id, at, event: 'RECORDS_SENT', actor: 'VISITOR', changed: [], earlierSending: false },
    ...{ files: 2, sentAs },
  });
  const BEFORE = '2026-12-20T01:00:00Z';
  const AFTER = '2026-12-28T01:00:00Z';
  const LATER = { ...ROUND, id: 'round-2', round: 2, receivedAt: AFTER, forMore: true };

  it('is about what was asked for, in every round after the first question', async () => {
    await open({
      ...asking({ open: false }),
      rounds: [
        { ...LATER, id: 'round-3', round: 3, kind: 'SUMMARY' },
        LATER,
        { ...ROUND, receivedAt: BEFORE },
      ],
      history: [
        sent(AFTER, 'h3', 'SUMMARY'),
        sent(AFTER, 'h2', 'FULL'),
        sent(BEFORE, 'h1', 'FULL'),
      ],
    });
    for (const sentence of [
      'Only a part of what was asked for.',
      'Everything that was asked for, as Harbour Medical says.',
      'Full record.',
      'The Old Practice sent 2 files and said that they are only a part of what was asked for.',
      'The Old Practice sent 2 files and said that they are everything that was asked for.',
      'The Old Practice sent 2 files and called them the full record.',
    ]) {
      expect(text().split(sentence)).toHaveLength(2);
    }
  });

  it('each round has its day, and its time when two came on one', async () => {
    await open({ rounds: [LATER, { ...ROUND, receivedAt: BEFORE }] });
    expect(headings().filter((one) => one.startsWith('Files of'))).toEqual([
      'Files of 28 December 2026',
      'Files of 20 December 2026',
    ]);
    cleanup();
    await open({
      rounds: [LATER, { ...ROUND, receivedAt: '2026-12-28T03:30:00Z' }],
    });
    const both = headings().filter((one) => one.startsWith('Files of'));
    expect(both).toHaveLength(2);
    expect(both[0]).toMatch(/\d:\d\d/);
    expect(new Set(both).size).toBe(2);
  });
});

it('a server that is older than the page doesn’t break it', async () => {
  await open({ askedFiles: undefined, moreFiles: undefined });
  expect(headings()).toContain("Quokka Inventedson's record is here");
  expect(button(ASK_BUTTON)).toBeUndefined();
});

it('a check of the Patient is offered at the end only when asking needs it', async () => {
  // One of the same signature is complete, so the server allows it for the pack.
  await open({ patientCheck: undefined, canCheckPatient: true, moreFiles: undefined }, 'finished');
  expect(text()).not.toContain(words.patientCheck.field);
});
