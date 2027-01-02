import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Need, Task } from './api/needsYou';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { forgetTask } from './features/needs-you/keptTask';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  EMAIL,
  HARBOUR,
  json,
  LIST,
  MORE_FILES,
  OPEN_ONE,
  PRACTICE,
  problem,
  requestIn,
  rowOf,
  saved,
  waiting,
  WORDS_ABOUT_PATIENT,
  type Answer,
  type Situation,
} from './testing/inventedRequests';

/** "Needs you", and what the page of a Request says about the next step (Story 5.6). */

const P = `practices/${PRACTICE}`;
const TASKS = `GET ${P}/needs-you`;
const TASKS_MARK = `GET ${P}/needs-you/mark`;
const AGAIN = `POST ${P}/requests/one/call-again`;
const TOLD = `POST ${P}/requests/one/told`;
const ALL = '/needs-you';
const CALLS = '/needs-you/calls';
const own = words.needsYou;

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];

const unreachable: Answer = () => Promise.reject(new TypeError('Invented'));
const oldPractice = {
  ...{ id: HARBOUR.id, name: HARBOUR.name, suburb: HARBOUR.suburb, state: HARBOUR.state },
} as NonNullable<Task['oldPractice']>;
const need = (reason: string, more: object = {}) => ({ reason, ...more }) as Need;
const task = (id: string, more: object = {}) =>
  ({
    ...{ id: `request-${id}`, step: 'CHECK_AND_SEND', call: false, request: id, pack: 'pack' },
    ...{ reference: `REF-${id}`, patient: `Quokka ${id}`, oldPractice, urgent: false },
    reasons: [need('TO_SEND')],
    ...more,
  }) as Task;
const toPhone = (id: string, more: object = {}) =>
  task(id, {
    ...{ step: 'PHONE_OLD_PRACTICE', call: true, phone: HARBOUR.phone },
    reasons: [need('LOCKED', { about: 'OLD_PRACTICE' })],
    ...more,
  });
const toTell = (id: string, more: object = {}) =>
  task(id, {
    ...{ id: `patient-${id}`, step: 'PHONE_PATIENT', call: true, phone: '0491570006' },
    ...{ callName: 'Signa Tory', signer: true },
    reasons: [need('TELL_PATIENT', { about: 'PATIENT', message: 'PROBLEM' })],
    ...more,
  });
const show = (mark: string, ...tasks: Task[]) => {
  answers[TASKS] = json({ tasks, today: '2026-12-24', now: { mark, askAgainSeconds: 15 } });
  answers[TASKS_MARK] = json({ mark, askAgainSeconds: 15 });
};

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const main = () => screen.getByRole('main');
const rows = () => [...document.querySelectorAll<HTMLElement>('[data-task]')];
const row = (id: string) => {
  const found = rows().find(({ dataset }) => dataset.task === id);
  if (!found) {
    throw new Error(`There is no row ${id}`);
  }
  return within(found);
};
const ids = () => rows().map(({ dataset }) => dataset.task);
const section = () => within(screen.getByRole('region', { name: own.todoTitle }));
const count = (what: string) => asked.filter((one) => one.what === what).length;
const say = (text: string, more: Record<string, string>) =>
  Object.entries(more).reduce((now, [name, value]) => now.replace(`{{${name}}}`, value), text);
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass();
}
async function follow(link: HTMLElement) {
  link.focus();
  fireEvent.click(link);
  await pass();
}
async function open(address: string) {
  window.history.replaceState(null, '', address);
  render(
    <StrictMode>
      <PrimeReactProvider value={PRIMEREACT}>
        <BrowserRouter>
          <App />
        </BrowserRouter>
      </PrimeReactProvider>
    </StrictMode>,
  );
  await pass();
}
async function openRequest(situation: Situation, more: object = {}, address = '/requests/one') {
  answers = { ...answers, ...answersIn(situation), [OPEN_ONE]: json(requestIn(situation, more)) };
  await open(address);
}

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  forgetTask();
  forgetMap();
  asked = [];
  answers = answersIn('sent');
  show('t1');
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('min-width'),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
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

describe('the list', () => {
  it('has each task once, in the order of the server, with why it waits and one next step', async () => {
    show(
      't1',
      toPhone('b', { urgent: true, appointment: '2026-12-25' }),
      task('a', { appointment: '2026-12-24' }),
      toTell('b', { appointment: '2026-12-23' }),
      task('c', { appointment: '2027-01-19', step: 'EXTEND_LINK' }),
    );
    await open(ALL);
    expect(ids()).toEqual(['request-b', 'request-a', 'patient-b', 'request-c']);
    const first = row('request-b');
    first.getByText('Quokka b');
    first.getByText(own.urgent);
    first.getByText(own.appointment.tomorrow);
    first.getByText(own.reason.LOCKED);
    first.getByText('(02) 5550 1234');
    expect(first.getAllByRole('link')).toHaveLength(1);
    expect(first.getByRole('link', { name: 'Phone Harbour Medical' }).getAttribute('href')).toBe(
      '/requests/b#what-to-do',
    );
    row('request-a').getByText(own.appointment.today);
    const told = row('patient-b');
    told.getByText(own.message.PROBLEM);
    told.getByText('Signa Tory signed for Quokka b.');
    told.getByText('0491 570 006');
    told.getByText(say(own.appointment.past, { day: '23 December 2026' }));
    row('request-c').getByText(say(own.appointment.other, { day: '19 January 2027' }));
  });

  it('has a filter for the calls, which is an address of its own', async () => {
    show('t1', toPhone('a'), task('b'), toTell('c'));
    await open(ALL);
    const all = screen.getByRole('link', { name: 'Everything (3)' });
    expect(all.getAttribute('aria-current')).toBe('page');
    await follow(screen.getByRole('link', { name: 'Needs a call (2)' }));
    expect(window.location.pathname).toBe(CALLS);
    expect(ids()).toEqual(['request-a', 'patient-c']);
    expect(
      screen.getByRole('link', { name: 'Needs a call (2)' }).getAttribute('aria-current'),
    ).toBe('page');
  });

  it.each([
    [ALL, own.nothing],
    [CALLS, own.noCalls],
  ])('says that nothing waits only when the server said so: %s', async (address, text) => {
    let answer: (response: Response) => void = () => undefined;
    answers[TASKS] = () => new Promise((resolve) => (answer = resolve));
    await open(address);
    for (const one of [own.nothing, own.noCalls]) {
      expect(main().textContent).not.toContain(one);
    }
    answer(new Response(null, { status: 500 }));
    answers[TASKS] = unreachable;
    await pass();
    for (const one of [own.nothing, own.noCalls]) {
      expect(main().textContent).not.toContain(one);
    }
    show('t1');
    await press(words.directory.again);
    screen.getByText(text);
  });

  it.each([
    ['CORRECT_FORM', '/prepare/pack'],
    ['SEND_FORM_AGAIN', '/requests/a#what-to-do'],
    ['CHECK_AND_SEND', '/requests/a#what-to-do'],
    ['COMPARE_DETAILS', '/requests/a#what-to-do'],
    ['OPEN_RECORD', '/requests/a#record'],
    ['EXTEND_LINK', '/requests/a#what-to-do'],
  ] as const)('leads to the place of %s', async (step, address) => {
    show('t1', task('a', { step }));
    await open(ALL);
    const link = row('request-a').getByRole('link', { name: own.step[step] });
    expect(link.getAttribute('href')).toBe(address);
  });

  it('leads from an address to the Old Practice, and names nobody', async () => {
    show('t1', {
      ...{ id: 'call-1', step: 'CHECK_ADDRESS', call: false, entry: oldPractice, urgent: false },
      reasons: [need('SECOND_CALL')],
    } as Task);
    await open(ALL);
    row('call-1').getByText(HARBOUR.name);
    const link = row('call-1').getByRole('link', { name: own.step.CHECK_ADDRESS });
    expect(link.getAttribute('href')).toBe('/old-practices');
  });

  it('never shows a code that only a later server knows', async () => {
    show('t1', task('a', { step: 'DANCE', reasons: [need('TOO_QUIET')] }));
    await open(ALL);
    row('request-a').getByText(own.reason.unknown);
    row('request-a').getByRole('link', { name: own.step.unknown });
    expect(main().innerHTML).not.toMatch(/DANCE|TOO_QUIET/);
  });

  it('says when there is no number', async () => {
    show(
      't1',
      toTell('a', { phone: undefined, callName: undefined }),
      toTell('b', { phone: undefined }),
    );
    await open(ALL);
    // Nobody knows who signed.
    row('patient-a').getByText(own.unknownSigner);
    row('patient-b').getByText(own.noNumber);
    row('patient-a').getByRole('link', { name: own.phoneSigner });
  });

  it('has no name or number of a Patient anywhere while names are hidden', async () => {
    localStorage.setItem('hide-names', 'yes');
    show('t1', toPhone('a'), toTell('b'), toTell('c', { signer: undefined }));
    await open(ALL);
    expect(document.documentElement.outerHTML).not.toMatch(WORDS_ABOUT_PATIENT);
    expect(document.documentElement.outerHTML).not.toContain('0491570006');
    row('request-a').getByText('REF-a');
    row('request-a').getByText('(02) 5550 1234');
    row('patient-b').getByRole('link', { name: own.phoneSigner });
    row('patient-c').getByRole('link', { name: own.phonePatient });
  });
});

describe('while it is open', () => {
  it('asks for the rows only when something changed', async () => {
    show('t1', toPhone('a'));
    await open(ALL);
    const before = count(TASKS);
    await pass(15_000);
    expect(count(TASKS_MARK)).toBeGreaterThan(0);
    expect(count(TASKS)).toBe(before);
    show('t2', toPhone('a'), task('b'));
    await pass(15_000);
    expect(ids()).toEqual(['request-a', 'request-b']);
    screen.getByText('Needs you: 2', { selector: '[aria-live]' });
  });

  it('goes on at the next row when the one with the keyboard is gone', async () => {
    show('t1', toPhone('a'), toPhone('b'), toPhone('c'));
    await open(ALL);
    row('request-b').getByRole('link').focus();
    show('t2', toPhone('a'), toPhone('c'));
    await pass(15_000);
    expect(document.activeElement).toBe(row('request-c').getByRole('link'));
    show('t3');
    await pass(15_000);
    expect(document.activeElement).toBe(screen.getByRole('heading', { level: 1 }));
  });

  it('keeps old rows after a failure, says so, and asks again at once when somebody wants it', async () => {
    show('t1', toPhone('a'));
    await open(ALL);
    answers[TASKS_MARK] = unreachable;
    await pass(15_000);
    expect(ids()).toEqual(['request-a']);
    show('t2', toPhone('b'));
    await press(words.directory.again);
    expect(ids()).toEqual(['request-b']);
    expect(screen.queryByRole('button', { name: words.directory.again })).toBeNull();
  });

  it('keeps nothing once the practice is suspended', async () => {
    show('t1', toPhone('a'));
    await open(ALL);
    answers[TASKS_MARK] = problem(403, 'practice-suspended');
    answers[TASKS] = problem(403, 'practice-suspended');
    await pass(15_000);
    expect(document.body.innerHTML).not.toContain('Quokka');
  });
});

describe('the way back', () => {
  it.each([
    [CALLS, 'the page of a Request', toPhone('one')],
    [ALL, 'the page of a Request', toPhone('one')],
    [ALL, 'the form', task('one', { step: 'CORRECT_FORM', reasons: [need('FORM_RETURNED')] })],
  ])('to %s from %s has the same row', async (address, _, opened) => {
    show('t1', toPhone('a'), opened, toPhone('z'));
    await open(address);
    await follow(row('request-one').getByRole('link'));
    expect(window.location.pathname).not.toBe(address);
    act(() => {
      window.history.back();
    });
    await pass(100);
    expect(window.location.pathname).toBe(address);
    expect(document.activeElement).toBe(row('request-one').getByRole('link'));
  });

  it('by the link of the page leads to the same filter', async () => {
    show('t1', toPhone('one'), task('b'));
    await open(CALLS);
    await follow(row('request-one').getByRole('link'));
    await follow(screen.getByRole('link', { name: own.title }));
    expect(window.location.pathname).toBe(CALLS);
    expect(document.activeElement).toBe(row('request-one').getByRole('link'));
  });
});

describe('the list of all Requests', () => {
  it('says what needs somebody, and until when a call was put off', async () => {
    const listed = { days: 4, since: '2026-12-20T13:30:00Z', hasNotes: false, toSendAgain: false };
    answers[LIST] = json({
      requests: [
        { ...rowOf(requestIn('locked')), ...listed },
        {
          ...{ ...rowOf(requestIn('sent')), ...listed, id: 'two', patient: 'Zoë Invented' },
          callAgainOn: '2027-01-05',
        },
      ],
      now: { mark: 'm1', askAgainSeconds: 15 },
    });
    await open('/requests');
    const [first, second] = screen
      .getAllByRole('listitem')
      .filter((one) => /Quokka|Zoë/.test(one.textContent));
    expect(first?.textContent).toContain(words.requests.needsYou);
    expect(first?.textContent).not.toContain('Call again on');
    expect(second?.textContent).toContain('Call again on 5 January 2027');
    expect(second?.textContent).not.toContain(words.requests.needsYou);
  });
});

describe('the History', () => {
  const putOff = words.history.putOff.OLD_PRACTICE;
  const DAYS = { before: '28 December 2026', after: '5 January 2027' };
  it.each([
    [{ callTo: 'OLD_PRACTICE', dayAfter: '2027-01-05' }, say(putOff.first, DAYS)],
    [
      { callTo: 'OLD_PRACTICE', dayBefore: '2026-12-28', dayAfter: '2027-01-05' },
      say(putOff.changed, DAYS),
    ],
    [{ callTo: 'PATIENT', dayAfter: '2027-01-05' }, say(words.history.putOff.PATIENT.first, DAYS)],
    // What only a later server knows.
    [{ callTo: 'SOMEBODY' }, words.history.event.CALL_AGAIN_CHOSEN],
    [{ event: 'PERSON_TOLD', told: 'ARRIVED' }, words.history.told.ARRIVED],
    [{ event: 'PERSON_TOLD', told: 'SOMETHING' }, words.history.event.PERSON_TOLD],
    ...(['SENT', 'ARRIVED', 'PROBLEM', 'WITHDRAWN'] as const).flatMap((told) =>
      (['PATIENT', 'SOMEONE_ELSE'] as const).flatMap((signedBy): [object, string][] => {
        const reader = { reader: words.history.emailed.reader[signedBy] };
        return [
          [{ event: 'PERSON_EMAILED', told, signedBy }, say(words.history.emailed[told], reader)],
          ...(['OVERTAKEN', 'NOT_DELIVERED', 'CAME_BACK', 'MARKED_AS_SPAM'] as const).map(
            (notTold): [object, string] => [
              { event: 'PERSON_NOT_EMAILED', told, signedBy, notTold },
              say(words.history.notEmailed[notTold][told], reader),
            ],
          ),
        ];
      }),
    ),
    [
      { event: 'PERSON_EMAILED', told: 'SOMETHING', signedBy: 'PATIENT' },
      words.history.event.PERSON_EMAILED,
    ],
    [
      { event: 'PERSON_NOT_EMAILED', told: 'SENT', signedBy: 'PATIENT', notTold: 'SOMETHING' },
      words.history.event.PERSON_NOT_EMAILED,
    ],
  ])('says what somebody did: %o', async (entry, text) => {
    const at = '2026-12-24T01:00:00Z';
    await openRequest('sent', {
      history: [
        {
          ...{ id: 'h1', event: 'CALL_AGAIN_CHOSEN', at, actor: 'PERSON', name: 'Lee Clinic' },
          ...{ changed: [], earlierSending: false, ...entry },
        },
      ],
    });
    expect(main().textContent).toContain(text);
  });
});

describe('what to do about a Request', () => {
  it('says why, what helps, whom to phone and with which words, without the Patient', async () => {
    await openRequest('locked');
    const here = section();
    here.getByText(own.reason.LOCKED);
    here.getByText(own.help.LOCKED);
    here.getByText('Harbour Medical: (02) 5550 1234');
    const script = here.getByText(/Hi, it's \[your name\] from Invented Clinic/);
    expect(script.textContent).toContain('7KQ-4TX');
    expect(script.textContent).not.toMatch(WORDS_ABOUT_PATIENT);
  });

  it.each(['NOT_COLLECTED', 'RECORD_BLOCKED', 'FILE_BLOCKED'] as const)(
    'names the button for more files only where it works: %s',
    async (reason) => {
      const more = {
        waiting: { ...requestIn('notCollected').waiting, reasons: [need(reason)], calls: [] },
      };
      const ways: [object, string][] = [
        [{ moreFiles: MORE_FILES }, own.helpAsking[reason]],
        [{ moreFiles: { ...MORE_FILES, missing: ['ADDRESS'] } }, own.help[reason]],
        [{ moreFiles: undefined }, own.help[reason]],
      ];
      for (const [files, text] of ways) {
        await openRequest('notCollected', { ...more, ...files });
        section().getByText(text);
        cleanup();
      }
      localStorage.setItem('hide-names', 'yes');
      await openRequest('notCollected', { ...more, moreFiles: MORE_FILES }, '/map/one');
      section().getByText(own.help[reason]);
      expect(screen.queryByText(words.more.button)).toBeNull();
    },
  );

  it('isn’t there when nothing waits', async () => {
    await openRequest('sent');
    expect(screen.queryByRole('region', { name: own.todoTitle })).toBeNull();
  });

  it('breaks no page while the release before still answers', async () => {
    await openRequest('locked', { waiting: undefined });
    expect(screen.queryByRole('region', { name: own.todoTitle })).toBeNull();
    screen.getByText('7KQ-4TX', { exact: false, selector: 'main *' });
    cleanup();
    await open('/map/one');
    screen.getByRole('button', { name: words.map.panel.close });
  });

  it('puts a call off until a day, with the calls that this page showed', async () => {
    await openRequest('locked');
    await press(own.callAgain);
    fireEvent.change(screen.getByLabelText(own.day), { target: { value: '5/1/2027' } });
    answers[AGAIN] = saved;
    const [call] = requestIn('locked').waiting.calls;
    answers[OPEN_ONE] = json(
      requestIn('locked', {
        waiting: {
          ...requestIn('locked').waiting,
          needsAction: false,
          calls: [{ ...call, putOffUntil: '2027-01-05' }],
        },
      }),
    );
    await press(own.save);
    expect(asked.find(({ what }) => what === AGAIN)?.body).toEqual({
      ...{ pressedBy: EMAIL, about: 'OLD_PRACTICE', version: 'v1', day: '5/1/2027' },
    });
    section().getByText(own.done.putOff);
    section().getByText(
      /Put off until Tuesday, 5 January 2027|Put off until Tuesday 5 January 2027/,
    );
    screen.getByRole('button', { name: own.changeDay });
  });

  it('says which days are possible', async () => {
    await openRequest('locked');
    await press(own.callAgain);
    fireEvent.change(screen.getByLabelText(own.day), { target: { value: '9/9/2029' } });
    answers[AGAIN] = problem(422, 'day-wrong', {
      ...{ why: 'TOO_LATE', first: '2026-12-25', last: '2027-01-07' },
    });
    await press(own.save);
    section().getByText(
      say(own.wrong.TOO_LATE, { first: '25 December 2026', last: '7 January 2027' }),
    );
    expect(screen.getByLabelText<HTMLInputElement>(own.day).value).toBe('9/9/2029');
  });

  it.each([
    [problem(409, 'request-changed'), own.refused['request-changed'], true],
    [problem(503, 'temporarily-unavailable'), own.refused['temporarily-unavailable'], false],
    [unreachable, own.refused.failed, false],
  ])(
    'says what became of it, and loads it again when it changed %#',
    async (answer, text, loads) => {
      await openRequest('locked');
      await press(own.callAgain);
      fireEvent.change(screen.getByLabelText(own.day), { target: { value: '5/1/2027' } });
      answers[AGAIN] = answer;
      const before = count(OPEN_ONE);
      await press(own.save);
      section().getByText(text);
      expect(count(OPEN_ONE) > before).toBe(loads);
    },
  );

  it('asks once whether they told them, and says which messages', async () => {
    const call = { ...{ about: 'PATIENT', version: 'v2', ids: ['c1', 'c2'] }, name: 'Signa Tory' };
    await openRequest('tellSigner', {
      waiting: {
        ...{ ...waiting, needsAction: true, calls: [call] },
        reasons: ['SENT', 'ARRIVED'].map((message) =>
          need('TELL_PATIENT', { about: 'PATIENT', message }),
        ),
      },
    });
    answers[TOLD] = saved;
    await press(own.told);
    const question = within(screen.getByRole('group', { name: own.toldQuestion }));
    expect(document.activeElement?.textContent).toBe(own.toldQuestion);
    expect(question.getAllByRole('listitem').map((one) => one.textContent)).toEqual([
      own.message.ARRIVED,
      own.message.SENT,
    ]);
    question.getByText(own.toldEffect);
    expect(count(TOLD)).toBe(0);

    await press(own.toldNo);
    expect(count(TOLD)).toBe(0);
    expect(document.activeElement).toBe(screen.getByRole('button', { name: own.told }));

    await press(own.told);
    answers[OPEN_ONE] = json(requestIn('sent'));
    await press(own.toldYes);
    expect(asked.filter(({ what }) => what === TOLD).map(({ body }) => body)).toEqual([
      { pressedBy: EMAIL, calls: ['c1', 'c2'] },
    ]);
    section().getByText(own.done.told);
    section().getByText(own.nothingHere);
    expect(screen.queryByRole('button', { name: own.told })).toBeNull();
  });

  const READERS = {
    PATIENT: { name: 'Quokka Inventedson' },
    SIGNER: { name: 'Signa Tory', signer: true },
    EXPECTED_SIGNER: { stillToSign: true },
  };
  const toCall = (messages: string[], more: object) => ({
    waiting: {
      ...{ ...waiting, needsAction: true },
      calls: [{ about: 'PATIENT', version: 'v2', ids: ['c1'], phone: '0491570006', ...more }],
      reasons: messages.map((message) => need('TELL_PATIENT', { about: 'PATIENT', message })),
    },
  });

  it.each([
    ...(['SENT', 'ARRIVED', 'PROBLEM', 'WITHDRAWN'] as const).flatMap((message) => [
      ['PATIENT', message, own.tell[message].PATIENT] as const,
      ['SIGNER', message, own.tell[message].SIGNER] as const,
    ]),
    ['EXPECTED_SIGNER', 'ARRIVED', own.tell.ARRIVED.EXPECTED_SIGNER] as const,
    ['EXPECTED_SIGNER', 'PROBLEM', own.tell.PROBLEM.EXPECTED_SIGNER] as const,
    ['EXPECTED_SIGNER', 'WITHDRAWN', own.tell.WITHDRAWN.EXPECTED_SIGNER] as const,
  ])(
    'has the words for %s about %s, and no Old Practice in them',
    async (reader, message, said) => {
      await openRequest('tellSigner', toCall([message], READERS[reader]));
      const script = section().getByText(
        say(own.say, { practice: 'Invented Clinic', words: said }),
      );
      expect(script.textContent).not.toMatch(/Harbour|[A-Z0-9]{3}-[A-Z0-9]{3}/);
      section().getByText(own.beforeTelling);
      // Why it is a problem is never said, so whoever phones sees the status.
      const status = section().queryByText(/^Only for you:/);
      expect(status?.textContent).toBe(
        message === 'PROBLEM' ? say(own.statusForYou, { status: 'Sent' }) : undefined,
      );
    },
  );

  it('says each news, the newest first, and only once who phones', async () => {
    await openRequest('tellSigner', toCall(['SENT', 'ARRIVED', 'PROBLEM'], READERS.PATIENT));
    const said = [
      ...screen.getByRole('region', { name: own.todoTitle }).querySelectorAll('p.bg-sea'),
    ].map((one) => one.textContent);
    expect(said).toEqual([
      say(own.say, { practice: 'Invented Clinic', words: own.tell.PROBLEM.PATIENT }),
      say(own.sayMore, { words: own.tell.ARRIVED.PATIENT }),
      say(own.sayMore, { words: own.tell.SENT.PATIENT }),
    ]);
  });

  it('has words without the news when only a later server knows it', async () => {
    await openRequest('tellSigner', toCall(['SENT', 'SOMETHING'], READERS.PATIENT));
    section().getByText(say(own.sayPatient, { practice: 'Invented Clinic' }));
    expect(main().textContent).not.toContain('SOMETHING');
  });

  it.each([
    [{ signer: true, phone: undefined }, `${own.phoneSigner}. ${own.unknownSigner}`],
    [
      { phone: undefined, name: 'Quokka' },
      say(own.phoneAt, { name: 'Quokka', phone: own.noNumber }),
    ],
    [{ stillToSign: true }, say(own.expectedSigner, { patient: 'Quokka Inventedson' })],
    [{ stillToSign: true, phone: undefined }, own.expectedNoNumber],
  ])('says whose number it is, or where to look: %o', async (more, text) => {
    await openRequest('tellSigner', toCall(['PROBLEM'], more));
    expect(screen.getByRole('region', { name: own.todoTitle }).textContent).toContain(text);
  });

  it('says without a name whose number it is while names are hidden', async () => {
    localStorage.setItem('hide-names', 'yes');
    await openRequest('tellSigner', toCall(['PROBLEM'], READERS.EXPECTED_SIGNER), '/map/one');
    section().getByText(own.phoneExpected);
    section().getByText(own.expectedHidden);
    expect(document.documentElement.outerHTML).not.toMatch(WORDS_ABOUT_PATIENT);
  });

  it('shows whom to phone on the Map only after somebody shows the names', async () => {
    localStorage.setItem('hide-names', 'yes');
    await openRequest('tellSigner', {}, '/map/one');
    section().getByText(own.phoneSigner);
    expect(document.documentElement.outerHTML).not.toMatch(WORDS_ABOUT_PATIENT);
    fireEvent.click(section().getByRole('button', { name: words.map.panel.details }));
    await pass();
    expect(document.activeElement?.textContent).toContain('Signa Tory: 0491 570 006');
  });
});

describe('before somebody ends or confirms it', () => {
  const told = words.personTold;
  const reader = told.reader;
  const stopOf = (onClosing?: object, onWithdrawal?: object) => ({
    stop: { ...requestIn('sent').stop, onClosing, onWithdrawal },
  });
  const ANY = /We email|is no news|to phone the p|doesn't tell/;

  it.each([
    ['EMAIL', 'PATIENT', say(told.email.PROBLEM, { reader: reader.PATIENT })],
    ['EMAIL', 'SIGNER', say(told.email.PROBLEM, { reader: reader.SIGNER })],
    ['CALL', 'PATIENT', say(told.CALL, { reader: reader.PATIENT })],
    ['CALL', 'EXPECTED_SIGNER', say(told.CALL, { reader: reader.EXPECTED_SIGNER })],
    ['TOLD_BEFORE', 'PATIENT', say(told.before.PROBLEM, { reader: reader.PATIENT })],
    ['NOBODY', 'SIGNER', say(told.NOBODY, { reader: reader.SIGNER })],
  ])('says who hears that it was closed: %s %s', async (telling, who, text) => {
    await openRequest('sent', stopOf({ telling, reader: who }));
    expect(main().textContent).not.toMatch(ANY);
    await press(words.stop.close);
    expect(main().textContent).toContain(text);
  });

  it('says who hears that it was withdrawn, by its own answer', async () => {
    await openRequest(
      'sent',
      stopOf({ telling: 'CALL', reader: 'PATIENT' }, { telling: 'EMAIL', reader: 'SIGNER' }),
    );
    await press(words.stop.withdraw);
    expect(main().textContent).toContain(say(told.email.WITHDRAWN, { reader: reader.SIGNER }));
    expect(main().textContent).not.toContain(say(told.CALL, { reader: reader.PATIENT }));
  });

  it.each([
    ['EMAIL', say(told.email.ARRIVED, { reader: reader.PATIENT })],
    ['TOLD_BEFORE', say(told.before.ARRIVED, { reader: reader.PATIENT })],
  ])('says who hears that the records have arrived: %s', async (telling, text) => {
    await openRequest('toConfirm', { arrival: { telling, reader: 'PATIENT' } });
    expect(main().textContent).not.toMatch(ANY);
    fireEvent.click(screen.getByRole('button', { name: /^Yes, all are/ }));
    await pass();
    expect(main().textContent).toContain(text);
  });

  it.each([
    [undefined],
    [{ telling: 'SOMETHING', reader: 'PATIENT' }],
    [{ telling: 'EMAIL', reader: 'SOMEBODY' }],
  ])('says nothing of what the server does not say, or only a later one: %o', async (onClosing) => {
    await openRequest('sent', stopOf(onClosing));
    await press(words.stop.close);
    expect(main().textContent).not.toMatch(ANY);
    expect(main().textContent).not.toMatch(/SOMETHING|SOMEBODY/);
  });
});
