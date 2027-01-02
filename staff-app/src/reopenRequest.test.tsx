import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import type { OpenedRequest } from './api/requests';
import { ReopenRequest } from './features/requests/ReopenRequest';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import {
  type Answer,
  answersIn,
  EMAIL,
  HARBOUR,
  json,
  map,
  MARK,
  mark,
  ON_MAP,
  OPEN_ONE,
  PRACTICE,
  problem,
  requestIn,
  saved,
  session,
  type Situation,
} from './testing/inventedRequests';

/** A closed Request that is opened again (Story 5.4). */

const ONE = `POST practices/${PRACTICE}/requests/one`;
const REOPEN = `${ONE}/reopen`;
const SINCE = '2026-12-20T13:30:00Z';
const SIGNED = { to: 'READY_TO_SEND', day: '2027-06-20', othersWait: false };
const FORM = { to: 'WAITING_FOR_SIGNATURE', day: '2027-01-28', othersWait: false };
const said = words.reopen;
const undo = words.stop;
const on = (text: string, day: string) => text.replace('{{day}}', day);

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];

const closed = (reopening: object | undefined, more: object = {}) =>
  json(requestIn('reopenable', { reopening, ...more }));
const unsigned = { signedForm: undefined, patientCheck: undefined, sent: undefined };
const text = () => document.querySelector('main')?.textContent ?? '';
const has = (name: string) => screen.queryByRole('button', { name }) !== null;
const link = (name: string) => screen.queryByRole('link', { name })?.getAttribute('href');
const pressed = () => asked.filter(({ what }) => what === REOPEN);
const pass = () => act(() => vi.advanceTimersByTimeAsync(0));
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass();
}
async function open(address = '/requests/one') {
  cleanup();
  window.history.replaceState(null, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
}
const show = async (answer: Answer) => {
  answers[OPEN_ONE] = answer;
  await open();
};

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  asked = [];
  answers = { ...answersIn('reopenable', 'STAFF'), [REOPEN]: saved };
  // The Map is as wide as on a computer.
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
  server.mockReset();
  vi.useRealTimers();
});

describe('a closed Request that can be opened again', () => {
  it('says to where, until when, and that nothing is sent', async () => {
    await open();
    expect(screen.getByRole('heading', { level: 2, name: said.title })).toBeTruthy();
    expect(text()).toContain(on(said.toSend, '20 June 2027'));
    expect(text()).toContain(said.oldLink);
    expect(text()).not.toContain(said.nothingSent);
    expect(text()).not.toContain(said.newHelp);

    await show(closed(SIGNED, { sent: undefined }));
    expect(text()).toContain(said.nothingSent);
    expect(text()).not.toContain(said.oldLink);

    await show(closed({ ...SIGNED, to: 'NEW_FROM_WEBSITE' }, { sent: undefined }));
    expect(text()).toContain(on(said.toCheck, '20 June 2027'));
    expect(text()).not.toContain(on(said.toSend, '20 June 2027'));
  });

  it('says it of one that nobody signed', async () => {
    await show(closed(FORM, unsigned));
    expect(text()).toContain(on(said.toSign, '28 January 2027'));
    expect(text()).not.toContain(said.nothingSent);
    expect(text()).not.toContain(said.othersWait);

    await show(closed({ ...FORM, othersWait: true }, unsigned));
    expect(text()).toContain(said.othersWait);

    await show(closed({ ...FORM, day: null }, unsigned));
    expect(text()).toContain(said.toSignNoDay);
  });

  it.each([
    ['NOT_BELIEVED', said.notBelieved],
    ['WRONG_DETAILS', said.wrongDetails],
  ])('warns before opening when it was closed for %s', async (closedChoice, warning) => {
    await show(closed(SIGNED, { closedChoice, closedNote: null }));
    expect(text()).toContain(warning);
    // The reason is hidden together with the names.
    localStorage.setItem('hide-names', 'yes');
    await open('/map/one');
    expect(has(said.open)).toBe(true);
    expect(text()).not.toContain(warning);
  });

  it('says what to do when the patient has changed their mind', async () => {
    await open();
    expect(text()).toContain(said.withdraw);
    await show(closed({ why: 'WITHDRAWN', othersWait: false }));
    expect(text()).not.toContain(said.withdraw);
  });

  it('says that it was sent since, and not that nothing was', async () => {
    await open();
    answers[OPEN_ONE] = json(requestIn('sent', { since: '2026-12-29T01:00:00Z' }));
    await press(said.open);
    expect(document.activeElement?.textContent).toBe(said.doneSent);
    expect(text()).not.toContain(said.done);
  });

  it('says it when somebody else has signed in on this computer', async () => {
    answers[REOPEN] = problem(401, 'not-signed-in');
    const onSessionChanged = vi.fn();
    const request = requestIn('reopenable') as unknown as OpenedRequest;
    render(
      <ReopenRequest
        {...{ practice: PRACTICE, email: EMAIL, request, onSessionChanged }}
        reload={undefined}
        onChanged={vi.fn()}
      />,
    );
    await press(said.open);
    expect(onSessionChanged).toHaveBeenCalledOnce();
    expect(document.activeElement?.textContent).toBe(said.refused['session-changed']);

    // The whole page asks who is signed in then. When it is the same person, it begins anew.
    await open();
    await press(said.open);
    expect(has(said.open)).toBe(true);
    expect(text()).not.toContain(said.done);
  });

  it('is opened in one press, and then says that nothing was sent', async () => {
    await open();
    answers[OPEN_ONE] = json(requestIn('toSend', { since: '2026-12-29T01:00:00Z' }));
    await press(said.open);
    expect(pressed()).toEqual([{ what: REOPEN, body: { pressedBy: EMAIL, since: SINCE } }]);
    expect(document.activeElement?.textContent).toBe(said.done);
    expect(has(said.open)).toBe(false);
    expect(screen.queryByRole('heading', { name: said.title })).toBeNull();
    expect(has(words.sending.send)).toBe(true);
  });

  it('is asked for once while the server works', async () => {
    let finish: (answer: Response) => void = () => undefined;
    answers[REOPEN] = () => new Promise((done) => (finish = done));
    await open();
    await press(said.open);
    await press(said.busy);
    expect(pressed()).toHaveLength(1);
    answers[OPEN_ONE] = json(requestIn('toSend'));
    finish(new Response(null, { status: 204 }));
    await pass();
    expect(text()).toContain(said.done);
  });

  it.each([
    ['request-changed', 409],
    ['cannot-reopen', 409],
    ['product-off', 403],
    ['practice-suspended', 403],
    ['not-found', 404],
    ['temporarily-unavailable', 503],
  ] as const)('says why nothing happened: %s', async (code, status) => {
    await open();
    answers[REOPEN] = problem(status, code);
    answers[OPEN_ONE] = closed({ ...SIGNED, to: null, why: 'SIGNATURE_TOO_OLD' });
    await press(said.open);
    expect(document.activeElement?.textContent).toBe(said.refused[code]);
    expect(text()).not.toContain(said.done);
    // What it says then is how it stands, except where the same press can still go well.
    expect(has(said.open)).toBe(code === 'temporarily-unavailable');
  });

  it('can be pressed once more when nothing answered', async () => {
    await open();
    answers[REOPEN] = () => Promise.reject(new TypeError('Invented'));
    await press(said.open);
    expect(document.activeElement?.textContent).toBe(said.refused.failed);
    answers[REOPEN] = saved;
    answers[OPEN_ONE] = json(requestIn('toSend'));
    await press(said.open);
    expect(text()).toContain(said.done);
    expect(text()).not.toContain(said.refused.failed);
    expect(pressed()).toHaveLength(2);
  });

  it('says so when it was opened and the page cannot load it', async () => {
    await open();
    answers[OPEN_ONE] = () => Promise.reject(new TypeError('Invented'));
    await press(said.open);
    expect(text()).toContain(said.done);
    expect(text()).toContain(said.notLoaded);
    expect(has(said.open)).toBe(false);
    answers[OPEN_ONE] = json(requestIn('toSend'));
    await press(said.again);
    expect(text()).not.toContain(said.notLoaded);
    expect(has(words.sending.send)).toBe(true);
  });

  it('has no button while the practice has to stop', async () => {
    answers['GET session'] = session({ role: 'STAFF', newRequestsStopped: true });
    await open();
    expect(text()).toContain(on(said.toSend, '20 June 2027'));
    expect(has(said.open)).toBe(false);
    await show(closed({ why: 'NOT_SENT_IN_TIME', othersWait: false }));
    expect(link(said.new)).toBeUndefined();
  });
});

describe('a closed Request that stays closed', () => {
  it.each([
    'WITHDRAWN',
    'NOT_SIGNED',
    'NOT_SENT_IN_TIME',
    'NOT_OUR_PATIENT',
    'NOT_ON_FORM',
    'SIGNATURE_TOO_OLD',
    'UNKNOWN',
  ] as const)('says why, and the way to a new one: %s', async (why) => {
    await show(closed({ why, day: '2026-12-19', othersWait: false }));
    expect(screen.getByRole('heading', { level: 2, name: said.cannotTitle })).toBeTruthy();
    expect(text()).toContain(on(said.why[why], '19 December 2026'));
    expect(has(said.open)).toBe(false);
    expect(text().includes(on(said.deleted, '19 December 2026'))).toBe(why !== 'SIGNATURE_TOO_OLD');
    expect(link(said.new)).toBe('/prepare/pack/another');
    expect(text()).toContain(said.newHelp);
  });

  it('says it of a reason that this page does not know yet', async () => {
    await show(closed({ why: 'INVENTED', othersWait: false }));
    expect(text()).toContain(said.why.UNKNOWN);
  });

  it('promises no Old Practice that nobody may use', async () => {
    await show(
      closed(
        { why: 'NOT_SIGNED', othersWait: false },
        { oldPractice: { ...HARBOUR, rejected: true } },
      ),
    );
    expect(text()).toContain(said.newHelpRejected);
    expect(text()).not.toContain(said.newHelp);
  });

  it('leads to the newer one', async () => {
    const other = { other: 'two', otherReference: '222-333' };
    await show(closed({ why: 'NEWER_REQUEST', othersWait: false, ...other }));
    expect(text()).toContain(said.why.NEWER_REQUEST);
    expect(link(said.other.replace('{{reference}}', '222-333'))).toBe('/requests/two');
    expect(link(said.new)).toBeUndefined();
  });

  it('begins the new one with the same Old Practice', async () => {
    await show(closed({ why: 'SIGNATURE_TOO_OLD', day: '2026-12-19', othersWait: false }));
    answers[`POST practices/${PRACTICE}/signing-packs/pack/open`] = json({
      ...{ id: 'pack', version: 1, state: 'SIGNED', name: 'Quokka Inventedson' },
      ...{ dateOfBirth: '1961-04-03', phone: '0491570006', someoneElseSigns: false },
      ...{ canCheckPatient: false, notBelieved: false, missing: [], requests: [] },
    });
    fireEvent.click(screen.getByRole('link', { name: said.new }));
    await pass();
    expect(text()).toContain(words.request.anotherSameHelp);
    expect(text()).not.toContain(words.request.anotherHelp);
    expect(text()).toContain(HARBOUR.name);
  });
});

describe('the question before somebody closes it', () => {
  const ask = async (situation: 'toSign' | 'toSend' | 'sent', reopening: object) => {
    const { stop } = requestIn(situation);
    await show(json(requestIn(situation, { stop: { ...stop, reopening } })));
    await press(words.stop.close);
  };

  it.each([
    ['toSign', FORM, undo.undoUnsigned],
    ['toSign', { ...FORM, othersWait: true }, undo.undoUnsignedOthers],
    ['toSend', SIGNED, on(undo.undoSigned, '20 June 2027')],
    ['sent', SIGNED, on(undo.undoSent, '20 June 2027')],
    ['toSend', { why: 'SIGNATURE_TOO_OLD', othersWait: false }, undo.undoTooOld],
    [
      'toSend',
      { why: 'NEWER_REQUEST', otherReference: '222-333', othersWait: false },
      undo.undoNewer.replace('{{reference}}', '222-333'),
    ],
  ] as const)('says whether it can be undone: %s %o', async (situation, reopening, expected) => {
    await ask(situation, reopening);
    expect(text()).toContain(expected);
    expect(text()).not.toContain(undo.noUndo);
    expect(text()).not.toContain(undo.noUndoSigned);
  });

  it('says that nobody believed is checked again first', async () => {
    await ask('toSend', SIGNED);
    expect(text()).not.toContain(undo.undoNotBelieved);
    const reason = screen.getByLabelText(undo.reason);
    fireEvent.change(reason, { target: { value: 'NOT_BELIEVED' } });
    expect(text()).toContain(undo.undoNotBelieved);
    // It is no comfort where nobody can open it again.
    await ask('toSend', { why: 'SIGNATURE_TOO_OLD', othersWait: false });
    fireEvent.change(screen.getByLabelText(undo.reason), { target: { value: 'NOT_BELIEVED' } });
    expect(text()).not.toContain(undo.undoNotBelieved);
  });

  const fill = (one: string) =>
    one.replaceAll('{{name}}', HARBOUR.name).replaceAll('{{phone}}', '(02) 5550 1234');

  it.each(['EMAIL', 'PHONE', 'PHONE_NOT_TOLD'] as const)(
    'says what the Old Practice hears of one that was opened again: %s',
    async (telling) => {
      const { stop } = requestIn('toSend');
      const { sent } = requestIn('reopenable') as unknown as { sent: object };
      await show(json(requestIn('toSend', { sent, stop: { ...stop, telling } })));
      for (const kind of ['close', 'withdraw'] as const) {
        await press(words.stop[kind]);
        expect(text()).toContain(fill(undo.telling[telling]));
        // Its link ended with the first end.
        expect(text()).toContain(fill(undo.linkStopped));
        expect(text()).not.toContain(fill(undo.linkStops));
        await press(undo.keep);
      }
    },
  );

  it('never says it of a patient who changed their mind', async () => {
    const { stop } = requestIn('sent');
    await show(json(requestIn('sent', { stop: { ...stop, reopening: SIGNED } })));
    await press(words.stop.withdraw);
    expect(text()).toContain(undo.noUndoSigned);
    expect(text()).not.toContain('open it again');
  });
});

describe('ending one that a colleague has closed meanwhile', () => {
  const end = async (kind: 'withdraw' | 'close', choice: string | undefined, then: Answer) => {
    await show(json(requestIn('sent')));
    await press(undo[kind]);
    if (choice) {
      fireEvent.change(screen.getByLabelText(undo.reason), { target: { value: choice } });
    }
    answers[`${ONE}/${kind}`] = problem(409, 'request-ended');
    answers[OPEN_ONE] = then;
    await press(undo[`${kind}Now`]);
    expect(text()).toContain(undo.refused['request-ended']);
  };
  const { withdraw, notBelieved } = undo.endedInstead;

  it('says the way that is left', async () => {
    await end('withdraw', undefined, closed(SIGNED));
    expect(text()).toContain(withdraw);
    await end('close', 'NOT_BELIEVED', closed(SIGNED));
    expect(text()).toContain(notBelieved);
    expect(text()).not.toContain(withdraw);
  });

  it('says none where there is none, or where it is as they wanted', async () => {
    await end('close', 'NOT_NEEDED', closed(SIGNED));
    expect(text()).not.toMatch(new RegExp(`${withdraw}|${notBelieved}`));
    await end('withdraw', undefined, closed({ why: 'WITHDRAWN', othersWait: false }));
    expect(text()).not.toContain(withdraw);
    await end('close', 'NOT_BELIEVED', closed({ why: 'SIGNATURE_TOO_OLD', othersWait: false }));
    expect(text()).not.toContain(notBelieved);
  });
});

describe('what a part of the page says about the time before the end', () => {
  const entry = { event: 'REQUEST_STATUS_CHANGED', at: SINCE, changed: [], actor: 'PERSON' };
  const end = (id: string) => ({ ...entry, id, from: 'OPENED', to: 'CLOSED' });
  const opening = (id: string) => ({ ...entry, id, from: 'CLOSED', to: 'READY_TO_SEND' });
  const FIRST = [opening('o1'), end('c1')];
  const SECOND = [opening('o2'), end('c2'), ...FIRST];

  let times = 0;

  /** Somebody else did it. The Map asks every few seconds, so there the page hears of it. */
  async function becomes(answer: Answer) {
    answers[OPEN_ONE] = answer;
    times += 1;
    answers[ON_MAP] = map(`next ${times}`);
    answers[MARK] = mark(`next ${times}`);
    await act(() => vi.advanceTimersByTimeAsync(20_000));
  }
  async function showOnMap(answer: Answer) {
    answers[OPEN_ONE] = answer;
    await open('/map/one');
  }

  interface Part {
    in: Situation;
    then: Situation;
    what: string;
    /** What it says after the press. */
    sentence: string;
    press: () => Promise<void>;
    /** What is there before and after. */
    more?: object;
  }
  const PARTS: Record<string, Part> = {
    resumed: {
      ...{ in: 'asksForHelp', then: 'extendable', what: 'resume', sentence: words.answer.done },
      more: { answers: requestIn('asksForHelp').answers },
      press: () => press(words.answer.resume),
    },
    unlocked: {
      ...{ in: 'locked', then: 'extendable', what: 'unlock', sentence: words.linkLock.done },
      press: () => press(words.linkLock.unlock),
    },
    extended: {
      ...{ in: 'extendable', then: 'extendable', what: 'extend' },
      sentence: words.linkTime.done.replace('{{day}}', '22 March 2027'),
      press: () => press(words.linkTime.extend.replace('{{day}}', '22 March 2027')),
    },
    paused: {
      ...{ in: 'paused', then: 'pausable', what: 'pause/end', sentence: words.pause.done.ended },
      press: () => press(words.pause.end),
    },
    sent: {
      ...{ in: 'leaving', then: 'toSend', what: 'undo', sentence: words.sending.done.undone },
      press: () => press(words.sending.undo),
    },
  };

  it.each(Object.entries(PARTS))('is gone once it was closed and opened: %s', async (_, part) => {
    // Twice, and each time it was opened before already, so only the newest opening counts.
    for (const [before, after] of [
      [[], FIRST],
      [FIRST, SECOND],
    ]) {
      await showOnMap(json(requestIn(part.in, { ...part.more, history: before })));
      answers[`${ONE}/${part.what}`] = saved;
      answers[OPEN_ONE] = json(requestIn(part.then, { ...part.more, history: before }));
      await part.press();
      expect(text()).toContain(part.sentence);
      // Nobody saw the page while it was closed.
      await becomes(json(requestIn(part.then, { ...part.more, history: after })));
      expect(text()).not.toContain(part.sentence);
    }
  });

  it.each(Object.entries(PARTS))('is gone while it is closed: %s', async (_, part) => {
    await showOnMap(json(requestIn(part.in, part.more)));
    answers[`${ONE}/${part.what}`] = saved;
    answers[OPEN_ONE] = json(requestIn(part.then, part.more));
    await part.press();
    expect(text()).toContain(part.sentence);
    await becomes(closed(SIGNED, part.more));
    expect(text()).not.toContain(part.sentence);
  });

  it.each([
    ['sending', 'toSend', 'send', words.sending.send, words.sending.refused],
    ['a pause', 'paused', 'pause/end', words.pause.end, words.pause.refused],
  ] as const)(
    'says nothing more of %s that failed once somebody else has closed it',
    async (_, situation, what, button, refused) => {
      await showOnMap(json(requestIn(situation)));
      answers[`${ONE}/${what}`] = problem(503, 'temporarily-unavailable');
      await press(button);
      expect(text()).toContain(refused['temporarily-unavailable']);
      await becomes(closed(SIGNED));
      expect(text()).not.toContain(refused['temporarily-unavailable']);
    },
  );

  it('says nothing more of a press that failed once somebody else has closed it', async () => {
    await showOnMap(json(requestIn('sent')));
    await press(undo.withdraw);
    answers[`${ONE}/withdraw`] = problem(503, 'temporarily-unavailable');
    await press(undo.withdrawNow);
    await press(undo.keep);
    await press(undo.withdraw);
    answers[`${ONE}/withdraw`] = problem(409, 'request-changed');
    await press(undo.withdrawNow);
    expect(text()).toContain(undo.refused['request-changed']);
    await becomes(closed(SIGNED));
    expect(text()).not.toContain(undo.refused['request-changed']);
  });

  it('keeps no reason that somebody chose or wrote for the first end', async () => {
    await showOnMap(json(requestIn('sent', { history: FIRST })));
    await press(undo.close);
    fireEvent.change(screen.getByLabelText(undo.reason), { target: { value: 'OTHER' } });
    fireEvent.change(screen.getByLabelText(undo.note), { target: { value: 'Moved away' } });
    await becomes(json(requestIn('toSend', { history: SECOND })));
    await press(undo.close);
    expect(screen.getByLabelText<HTMLSelectElement>(undo.reason).value).toBe('');
    fireEvent.change(screen.getByLabelText(undo.reason), { target: { value: 'OTHER' } });
    expect(screen.getByLabelText<HTMLTextAreaElement>(undo.note).value).toBe('');
  });

  it('keeps what somebody types while nothing of this kind happens', async () => {
    await showOnMap(json(requestIn('sent', { history: FIRST })));
    await press(undo.close);
    fireEvent.change(screen.getByLabelText(undo.reason), { target: { value: 'NOT_NEEDED' } });
    await becomes(json(requestIn('locked', { history: [{ ...end('x'), to: 'SENT' }, ...FIRST] })));
    expect(screen.getByLabelText<HTMLSelectElement>(undo.reason).value).toBe('NOT_NEEDED');
  });
});

describe('after it was opened again', () => {
  it('says that the next email brings a new link, because there was one', async () => {
    const { sent } = requestIn('reopenable') as unknown as { sent: object };
    await show(json(requestIn('toSend', { sent })));
    expect(text()).toContain(words.sending.helpAgain);
    await show(json(requestIn('toSend')));
    expect(text()).toContain(words.sending.help);
    expect(text()).not.toContain(words.sending.helpAgain);
  });

  it('can end once more, and is opened once more', async () => {
    answers[`${ONE}/close`] = saved;
    await open();
    answers[OPEN_ONE] = json(requestIn('toSend', { since: '2026-12-29T01:00:00Z' }));
    await press(said.open);
    await press(words.stop.close);
    fireEvent.change(screen.getByLabelText(words.stop.reason), { target: { value: 'NOT_NEEDED' } });
    answers[OPEN_ONE] = closed(SIGNED, { since: '2026-12-29T02:00:00Z' });
    await press(words.stop.closeNow);
    // Nothing of the first opening is left.
    expect(text()).not.toContain(said.done);
    await press(said.open);
    expect(pressed().map(({ body }) => (body as { since: string }).since)).toEqual([
      SINCE,
      '2026-12-29T02:00:00Z',
    ]);
  });

  it('says in the History that it was opened, and to where', async () => {
    const entry = { id: 'e', event: 'REQUEST_STATUS_CHANGED', at: SINCE, changed: [] };
    await show(
      json(
        requestIn('toSend', {
          history: [{ ...entry, actor: 'PERSON', from: 'CLOSED', to: 'READY_TO_SEND' }],
        }),
      ),
    );
    expect(document.body.textContent).toContain(
      words.history.reopened.replace('{{to}}', words.request.status.READY_TO_SEND),
    );
  });
});
