import { act, cleanup, fireEvent, render } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { forgetNotes } from './features/requests/keptNote';
import './i18n';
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

/** "Arrived another way" on the page of a Request (Story 5.7). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const AT = '2026-12-24T01:00:00Z';
const SINCE = '2026-12-20T13:30:00Z';
const ARRIVE = `POST practices/${PRACTICE}/requests/one/arrived`;
const TITLE = 'Arrived another way';
const RECORD = 'Record it';
const QUESTION = 'How did the record arrive?';
const DONE = 'It is recorded. This Request is complete.';
const PHONE = '(02) 5550 1234';
const UNDO = "You can't undo this, and you can't change later how the record arrived.";
const USB =
  "Don't plug it into a practice computer. It can carry a virus. Give it to your IT provider. Or ask Harbour Medical to upload the files instead: then ";
const TOO_LATE =
  "Nothing was recorded, because something happened to this Request meanwhile, and now it can't be recorded. Look at its status.";
const CHOOSE_AGAIN =
  'Nothing was changed, because something happened to this Request meanwhile. Look at its status. If you still want to record this, choose again, and read what that does now.';
const FAILED =
  "We can't say whether it was recorded, because the server didn't answer. Please try again: it never counts twice.";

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
const list = () =>
  [...document.querySelectorAll('label')].find((one) => plain(one.textContent).trim() === QUESTION)
    ?.control as HTMLSelectElement | undefined;
async function choose(route: string) {
  const one = list();
  if (!one) {
    throw new Error('There is no question');
  }
  fireEvent.change(one, { target: { value: route } });
  await pass();
}
const headings = () =>
  [...document.querySelectorAll('h1, h2, h3')].map((one) => plain(one.textContent));
const alerts = () =>
  [...document.querySelectorAll('[role=alert]')].map((one) => plain(one.textContent)).join('');
const presses = () =>
  asked.filter(({ what }) => what === ARRIVE).map(({ body }) => body as Record<string, string>);
const focused = () => plain(document.activeElement?.textContent);

/** What the page gets when it asks for the Request again. */
const later = (situation: Situation, more: object = {}) => {
  answers[OPEN_ONE] = json(requestIn(situation, { since: AT, ...more }));
};
const arrived = (more: object = {}, page: object = {}) => ({
  ...{ confirmed: undefined, moreFiles: MORE_FILES, told: 'WAITING' },
  otherArrival: { route: 'PAPER', at: AT, by: 'Robin Reception', toldOfEnd: false, ...more },
  ...page,
});
async function open(more: object = {}, situation: Situation = 'sent') {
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
async function openQuestion(more: object = {}, situation?: Situation) {
  await open(more, situation);
  await press(TITLE);
}
async function record(route = 'PAPER') {
  await choose(route);
  await press(RECORD);
}
beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  forgetNotes();
  forgetMap();
  window.history.replaceState(null, '', '/requests/one');
  answers = { [ARRIVE]: saved };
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

describe('a Request that cannot arrive another way', () => {
  it('is shown without any of it', async () => {
    for (const situation of ['toSign', 'finished'] as const) {
      await open({}, situation);
      expect(headings()).toContain('History');
      expect(text()).not.toContain(TITLE);
      cleanup();
    }
  });
});

describe('the question', () => {
  it('says what stops, what is deleted and who hears of it, and sends what the page showed', async () => {
    await open({
      askedFiles: [{ id: 'asked-2', press: 'x', at: AT, message: 'Page', open: true }],
    });
    expect(text()).toContain(
      'If the record came by post or in another way, you can record that here. This Request is then complete.',
    );
    await press(TITLE);
    expect(focused()).toBe(TITLE);
    for (const sentence of [
      'Harbour Medical, 7KQ-4TX',
      'The link of Harbour Medical stops working at once, also where the Request is open now. No more reminders are sent.',
      "Files that Harbour Medical added but hasn't sent yet are deleted.",
      "We email Harbour Medical that nothing more is needed. The email doesn't say how the record arrived.",
      `${UNDO} If something is missing, you can ask Harbour Medical for more files, as long as their email address is confirmed.`,
    ]) {
      expect(text()).toContain(sentence);
    }
    expect(text()).not.toContain('The same signature is for');
    await press(RECORD);
    expect(text()).toContain('Choose how it arrived.');
    expect(presses()).toHaveLength(0);
    later('complete', arrived());
    await record();
    expect(presses()).toEqual([
      {
        ...{ route: 'PAPER', status: 'SENT', since: SINCE, telling: 'EMAIL' },
        ...{ asked: 'asked-2', pressedBy: EMAIL },
      },
    ]);
    expect(text()).toContain('Complete: the record arrived on paper.');
    expect(text()).toContain('Robin Reception recorded it on');
    expect(text()).toContain(
      "Harbour Medical gets an email that nothing more is needed. It hadn't left yet when this page was loaded.",
    );
    expect(text()).not.toContain(DONE);
    expect(button(TITLE)).toBeUndefined();
  });

  it.each([
    ['EMAIL', 'PATIENT', 'We email the patient that the records have arrived.'],
    [
      'CALL',
      'SIGNER',
      '"Needs you" asks somebody at your practice to phone the person who signed.',
    ],
    ['TOLD_BEFORE', 'PATIENT', 'For the patient, this is no news: they were told already'],
  ] as const)('says with %s to the %s who hears that it arrived', async (telling, reader, says) => {
    await openQuestion({ arrival: { telling, reader } });
    expect(text()).toContain(says);
  });

  it('says nothing of the Patient when the server says nothing', async () => {
    await openQuestion();
    expect(text()).not.toMatch(
      /that the records have arrived|asks somebody at your practice to phone/,
    );
  });

  it('warns of a USB stick, and of nothing for the other ways', async () => {
    await openQuestion();
    await choose('USB');
    expect(text()).toContain(`${USB}don't record anything here, because that stops their link.`);
    for (const route of ['PAPER', 'SECURE_MESSAGING', 'OTHER', '']) {
      await choose(route);
      expect(text()).not.toContain('It can carry a virus');
    }
  });

  it.each(['refused', 'toSend'] as const)('knows at %s that the link has stopped', async (now) => {
    await openQuestion({ arriving: { telling: 'EMAIL' } }, now);
    await choose('USB');
    expect(text()).toContain(`${USB}send the Request again first.`);
    expect(text()).toContain('The link of Harbour Medical has stopped already.');
    expect(text()).not.toContain('stops their link');
    expect(text()).not.toContain("hasn't sent yet are deleted");
  });

  it('says that files which are being checked are deleted', async () => {
    await openQuestion({}, 'arriving');
    expect(text()).toContain(
      'Files from Harbour Medical have arrived and are being checked. They are deleted if you record this. If you wait until the check is over, you can use those that pass.',
    );
    expect(text()).not.toContain("hasn't sent yet are deleted");
  });

  it('says that the others of the same signature go on', async () => {
    await openQuestion({
      stop: { ...requestIn('toSign').stop, others: 2 },
      sentOthers: [
        { id: 'two', reference: '8LR-5VX', status: 'OPENED', oldPractice: 'Bay Clinic' },
      ],
    });
    expect(text()).toContain(
      'The same signature is for 2 other Requests too. They go on unchanged.',
    );
    expect(text()).toContain("don't end with this one");
    expect(text()).toContain('8LR-5VX, Bay Clinic');
  });

  it.each([
    [
      'toSend',
      'NOBODY',
      undefined,
      'Harbour Medical never got this Request, so nobody tells them anything.',
    ],
    ...(['EMAILED', 'WAITING'] as const).map(
      (earlier) =>
        [
          ...(['toSend', 'NOBODY', earlier] as const),
          "We don't email Harbour Medical now. For them, this Request had ended before somebody opened it again.",
        ] as const,
    ),
    ...(['NOT_TOLD', 'UNSURE'] as const).map(
      (earlier) =>
        [
          ...(['toSend', 'NOBODY', earlier] as const),
          `We don't email Harbour Medical now. When this Request ended before, no email told them, so somebody had to phone. If nobody has, please phone them: ${PHONE}.`,
        ] as const,
    ),
    [
      ...(['sent', 'NOBODY', 'EMAILED'] as const),
      "We don't email Harbour Medical now. They heard before that nothing more is needed, and no newer email with a link has reached them.",
    ],
    [
      'sent',
      'NOBODY',
      undefined,
      "The email with the link hasn't left, or never reached Harbour Medical.",
    ],
    ['sent', 'PHONE', undefined, `Please phone them: ${PHONE}.`],
    [
      'sent',
      'PHONE_UNSURE',
      undefined,
      `we don't send them another email. Please phone them: ${PHONE}.`,
    ],
    [
      'sent',
      'PHONE_EARLIER',
      undefined,
      `may have got an earlier one. Please phone them: ${PHONE}.`,
    ],
    [
      'toSend',
      'PHONE_NOT_TOLD',
      undefined,
      `we don't send another one. Please phone them: ${PHONE}.`,
    ],
  ] as const)('at %s with %s and %s says who hears of it', async (now, telling, earlier, says) => {
    await openQuestion({ arriving: { telling, ...(earlier && { earlier }) } }, now);
    expect(text()).toContain(says);
    expect(text()).not.toContain('We email Harbour Medical that');
  });

  it('goes away with "Go back", and its button has the focus again', async () => {
    await openQuestion();
    await choose('USB');
    await press('Go back');
    expect(document.activeElement).toBe(button(TITLE));
    await press(TITLE);
    expect(list()?.value).toBe('');
    expect(presses()).toHaveLength(0);
  });
});

describe('what it is once it is recorded', () => {
  it.each([
    ['USB', 'Complete: the record arrived on a USB stick.'],
    ['PAPER', 'Complete: the record arrived on paper.'],
    ['SECURE_MESSAGING', 'Complete: the record arrived by secure messaging.'],
    ['OTHER', 'This Request is complete.'],
    ['INVENTED', 'This Request is complete.'],
  ])('says it for %s', async (route, says) => {
    await open(arrived({ route }), 'complete');
    expect(headings()).toContain(TITLE);
    expect(text()).toContain(says);
    expect(text()).not.toContain('the record arrived another way');
  });

  it('names nobody when the server knows no name', async () => {
    await open(arrived({ by: undefined }), 'complete');
    expect(text()).toContain('It was recorded on 24 December 2026');
    expect(text()).not.toMatch(/recorded it|null|undefined/);
  });

  it.each([
    ['EMAILED', false, 'We have sent Harbour Medical an email that nothing more is needed.'],
    [
      ...(['NOT_TOLD', false] as const),
      `We couldn't tell Harbour Medical by email that nothing more is needed. Please phone them: ${PHONE}.`,
    ],
    [
      ...(['UNSURE', false] as const),
      `so we haven't told them that nothing more is needed. Please phone them: ${PHONE}.`,
    ],
    [
      ...(['EMAILED', true] as const),
      'We have sent Harbour Medical an email that says that the Request has ended.',
    ],
    [
      ...(['NOT_TOLD', true] as const),
      `We couldn't tell Harbour Medical by email that the Request has ended. Please phone them: ${PHONE}.`,
    ],
  ])('says for %s, of an end before it: %s', async (told, toldOfEnd, says) => {
    await open(arrived({ toldOfEnd }, { told }), 'complete');
    expect(text()).toContain(says);
  });

  it.each([
    ['USB', 'Arrived another way: USB stick. The Request is complete.'],
    ['OTHER', 'Arrived another way. The Request is complete.'],
  ])('is in the History for %s', async (route, says) => {
    const event = { id: 'e', event: 'REQUEST_STATUS_CHANGED', at: AT, changed: [] };
    const history = [{ ...event, from: 'SENT', to: 'COMPLETE', actor: 'PERSON', route }];
    await open(arrived({ route }, { history }), 'complete');
    expect(text()).toContain(says);
  });

  it.each([1, 2])('speaks of %s file with a virus and not of a record', async (count) => {
    const files = ROUND.files.slice(0, count).map((one) => ({ ...one, blocked: true }));
    await open(arrived({}, { rounds: [{ ...ROUND, files }] }), 'complete');
    expect(headings()).toContain(
      count === 1 ? 'One file with a virus is still here' : '2 files with a virus are still here',
    );
    expect(text()).toContain(
      count === 1
        ? "Nobody can open it, and you don't need to do anything.We delete this file on 20 January 2027."
        : "Nobody can open them, and you don't need to do anything.We delete these files on 20 January 2027.",
    );
    expect(text()).not.toContain('record is here');
    expect(text()).not.toContain('You need to check every file yourself');
  });
});

describe('while the practice has files that nobody has confirmed', () => {
  const held = { arriving: { telling: 'EMAIL', heldUntil: '2027-01-20' } };
  const LINK = 'Until then, the link of Harbour Medical stays open.';
  const MAY = 'Harbour Medical may still get reminders.';
  const PAUSE = 'You can pause the reminders on this page.';

  it('says until when, that the link stays open, and where reminders are paused', async () => {
    await open(held, 'pausable');
    expect(headings()).toContain(TITLE);
    expect(button(TITLE)).toBeUndefined();
    expect(text()).toContain("You can't record this yet.");
    expect(text()).toContain('they are deleted on 20 January 2027, and after that you can record');
    expect(text()).toContain(`${LINK} ${MAY} ${PAUSE}`);
    expect(button('Pause reminders')).toBeDefined();
  });

  it('says nothing of reminders while they are paused', async () => {
    await open(held, 'paused');
    expect(text()).toContain(LINK);
    expect(text()).not.toContain(MAY);
  });

  it('says nothing of a link that has stopped', async () => {
    await open(held, 'refused');
    expect(text()).toContain("You can't record this yet.");
    expect(text()).not.toContain(LINK);
  });
});

describe('after an answer', () => {
  it('says that it is recorded until the page knows it, and no longer', async () => {
    await openQuestion();
    answers[OPEN_ONE] = problem(503, 'database-unavailable');
    await record();
    expect(text()).toContain(DONE);
    expect(focused()).toBe(DONE);
    expect(button(TITLE)).toBeUndefined();
    // A colleague has asked for more files since.
    later('sent');
    await press('Try again');
    expect(text()).not.toContain(DONE);
    expect(button(TITLE)).toBeDefined();
  });

  it('keeps the question and the way after a failure, and repeats it', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(503, 'database-unavailable');
    await record('SECURE_MESSAGING');
    expect(alerts()).toBe(FAILED);
    expect(focused()).toBe(FAILED);
    expect(list()?.value).toBe('SECURE_MESSAGING');
    answers[ARRIVE] = problem(503, 'temporarily-unavailable');
    await press(RECORD);
    expect(alerts()).toBe('Nothing was changed, because it took too long. Please try again.');
    answers[ARRIVE] = saved;
    later('complete', arrived({ route: 'SECURE_MESSAGING' }));
    await press(RECORD);
    expect(alerts()).toBe('');
    expect(presses()).toHaveLength(3);
    expect(new Set(presses().map((one) => JSON.stringify(one))).size).toBe(1);
  });

  it('asks to choose again when something else is so now', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(409, 'request-changed');
    later('arriving');
    await record();
    expect(alerts()).toBe(CHOOSE_AGAIN);
    expect(list()).toBeUndefined();
    await press(TITLE);
    expect(alerts()).toBe('');
    expect(list()?.value).toBe('PAPER');
    expect(text()).toContain('are being checked. They are deleted');
  });

  it.each(['finished', 'notCollected'] as const)(
    'never asks to choose again when nobody can at %s',
    async (now) => {
      await openQuestion();
      answers[ARRIVE] = problem(409, 'request-changed');
      later(now);
      await record();
      expect(alerts()).toBe(TOO_LATE);
      expect(text()).not.toContain('choose again');
    },
  );

  it('names the other way that a colleague has recorded', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(409, 'request-changed');
    later('complete', arrived({ route: 'USB' }));
    await record('PAPER');
    expect(alerts()).toBe(
      'Nothing was changed, because a colleague has recorded another way: USB stick.',
    );
    expect(text()).toContain('Complete: the record arrived on a USB stick.');
  });

  it('says nothing beside Complete when a colleague has recorded the same', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(409, 'request-changed');
    later('complete', arrived());
    await record();
    expect(alerts()).toBe('');
  });

  it('says that files have arrived', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(409, 'request-received');
    later('arrived');
    await record();
    const says =
      'Nothing was changed. Files have arrived. Say whether they belong to this patient.';
    expect(alerts()).toContain(says);
  });

  it.each([
    ['request-received', 'Files have arrived.'],
    ['files-held', 'files that nobody has confirmed'],
  ])('says %s no longer once it is not so any more', async (code, says) => {
    await openQuestion();
    answers[ARRIVE] = problem(409, code);
    answers[OPEN_ONE] = problem(503, 'database-unavailable');
    await record();
    expect(alerts()).toContain(says);
    later('complete');
    await press('Try again');
    expect(alerts()).toBe('');
  });

  it('shows the day after files have stood in the way', async () => {
    await openQuestion();
    answers[ARRIVE] = problem(409, 'files-held');
    later('sent', { arriving: { telling: 'EMAIL', heldUntil: '2027-01-20' } });
    await record();
    expect(alerts()).toBe(
      'Nothing was changed, because your practice still has files that nobody has confirmed.',
    );
    expect(text()).toContain('they are deleted on 20 January 2027');
  });
});
