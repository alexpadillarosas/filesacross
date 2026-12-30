import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { StrictMode } from 'react';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';

/** Another address for an Old Practice, which two people must want (Story 3.9). */

const EMAIL = 'kim@clinic.example';
const PRACTICE = '0190c1a0-0000-7000-8000-00000000000a';
const BASE = `practices/${PRACTICE}/directory`;
const ENTRY = `GET ${BASE}/entries/harbour`;
const WAITING = `GET ${BASE}/changes/waiting`;
const CHECK = `POST ${BASE}/entries/harbour/changes/check`;
const PROPOSE = `POST ${BASE}/entries/harbour/changes`;
const DECIDE = `POST ${BASE}/changes/change-1/decide`;
const TAKE_BACK = `POST ${BASE}/changes/change-1/take-back`;
const PLACE = 'Harbour Medical in Nowra';
const OLD = 'records@harbour.example';
const NEW = 'reception@harbour.example';
const PAGE = 'https://harbour.example/contact';
const HARBOUR = {
  ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
  ...{ phone: '0255501234', listing: PAGE, emailState: 'CONFIRMED', email: OLD },
};
const said = words.change;
const named = (text: string) => text.replaceAll('{{place}}', PLACE);
const effect = (text: string) => text.replaceAll('{{before}}', OLD).replaceAll('{{after}}', NEW);

const problem =
  (status: number, code: string, more: object = {}) =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const unreachable = () => Promise.reject(new TypeError('failed'));
const OURS = nameOfPalette(LAVENDER);
const session = (more: object) => () =>
  Response.json({
    ...{ state: 'SIGNED_IN', email: EMAIL, timeZone: 'Australia/Sydney' },
    ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
    ...more,
  });
const change = (more: object = {}) => ({
  ...{ id: 'change-1', oldPractice: HARBOUR, phone: '0255501234', listing: PAGE },
  ...{ oldEmail: OLD, newEmail: NEW, proposedBy: 'Bo Invented' },
  ...{ proposedAt: '2026-12-24T01:00:00Z', own: false, state: 'WAITING' },
  ...{ possibleDuplicate: false, decideBy: '2026-12-31T01:00:00Z', decidedBySuperAdmin: false },
  ...more,
});
const seen =
  (more: object = {}) =>
  () =>
    Response.json({
      ...{ oldPractice: HARBOUR, address: 'CONFIRMED', missingChecks: [] },
      ...{ needsSecond: false, onlyFilesAcross: false, changeProposed: false },
      ...more,
    });
const proposed = (more: object = {}) =>
  seen({ address: 'CHANGE_PROPOSED', changeProposed: true, change: change(more) });

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const text = () => document.body.textContent;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const status = () => screen.getByRole('status').textContent;
const reason = () =>
  screen
    .getAllByRole('alert')
    .map((place) => place.textContent)
    .join('');
const button = (name: string | RegExp) => screen.queryByRole('button', { name });
const bodies = (what: string) => asked.filter((one) => one.what === what).map(({ body }) => body);
const type = (label: string, value: string) => {
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
};
const valueOf = (label: string) => screen.getByLabelText<HTMLInputElement>(label).value;
/** What stands beside a label. */
const detail = (label: string) =>
  [...document.querySelectorAll('dt')].find((one) => one.textContent === label)?.nextElementSibling
    ?.textContent;
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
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
  await pass(0);
}
async function openEntry() {
  await open('/old-practices');
  type(words.directory.search, 'harbour');
  await pass(300);
  await press('Harbour Medical, Nowra, NSW');
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': session({ role: 'STAFF', practice: PRACTICE }),
    'GET status': () => Response.json({ status: 'running' }),
    'GET remembered-computers': () => Response.json({ remembered: false, possible: true }),
    [`GET practices/${PRACTICE}`]: () =>
      Response.json({
        name: 'Invented Clinic',
        check: { version: 1, checked: true, stopped: false, changed: [] },
      }),
    [`POST ${BASE}/search`]: () =>
      Response.json({ entries: [HARBOUR], more: false, tooShort: false, tooLong: false }),
    [`GET ${BASE}/calls/waiting`]: () =>
      Response.json({ calls: [], more: false, onlyFilesAcross: false }),
    [WAITING]: () => Response.json({ changes: [] }),
    [ENTRY]: seen(),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const sent = await request.text();
    asked.push({ what, body: sent ? JSON.parse(sent) : undefined });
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

describe('proposing another address', () => {
  async function fillIn() {
    await openEntry();
    await press(said.start);
    fireEvent.click(screen.getByRole('checkbox', { name: /^I called \(02\) 5550 1234/ }));
    type(words.call.listing, PAGE);
    type(words.call.emailGiven, ' Reception@Harbour.example');
  }
  async function review(newEmail = NEW) {
    await fillIn();
    answers[CHECK] = () => Response.json({ oldEmail: OLD, listing: PAGE, newEmail });
    await press(words.call.check);
  }

  it('shows both addresses and what it does to everybody, before anything is saved', async () => {
    await fillIn();
    expect(heading()).toBe(said.formTitle);
    expect(text()).toContain(said.formHelp.replace('{{address}}', OLD));
    answers[CHECK] = () => Response.json({ oldEmail: OLD, listing: PAGE, newEmail: NEW });
    await press(words.call.check);

    expect(bodies(CHECK)).toEqual([
      { called: true, listing: PAGE, email: ' Reception@Harbour.example' },
    ]);
    expect(heading()).toBe(said.saveTitle);
    expect(text()).toContain(OLD);
    expect(text()).toContain(NEW);
    expect(text()).toContain(said.holdsAll);
    expect(text()).toContain(said.seenBy);
    expect(text()).not.toContain(said.lookTwice);
    expect(bodies(PROPOSE)).toEqual([]);

    // An answer that was lost proposes nothing twice.
    answers[PROPOSE] = unreachable;
    await press(said.save);
    expect(reason()).toBe(said.refused.failed);
    answers[PROPOSE] = proposed({ own: true });
    await press(said.save);
    const [first, second] = bodies(PROPOSE);
    expect(second).toEqual(first);
    expect(first).toEqual({
      form: expect.any(String) as string,
      typedBy: EMAIL,
      oldEmail: OLD,
      details: { called: true, listing: PAGE, email: NEW },
    });
    expect(status()).toBe(said.done.WAITING);
    expect(text()).toContain(said.proposed);
    expect(button(said.start)).toBeNull();
  });

  it('warns of another part after the @, and of one where anybody gets an address', async () => {
    await review('harbour@gmail.com');
    expect(text()).toContain(said.lookTwice);
    expect(text()).toContain(said.warning.otherDomain);
    expect(text()).toContain(said.warning.freeMail);
    expect(text()).not.toContain(said.warning.sharedEmail);
  });

  it('says everything that is wrong together, and keeps what was typed', async () => {
    await fillIn();
    const wrong = { wrong: ['CALL_MISSING', 'LISTING_WRONG', 'EMAIL_WRONG'] };
    answers[CHECK] = problem(422, 'entry-call-wrong', wrong);
    await press(words.call.check);
    expect(text()).toContain('Call the number first, and then tick this.');
    expect(text()).toContain('It must start with https://.');
    expect(text()).toContain('This is not a complete email address.');
    answers[CHECK] = unreachable;
    await press(words.call.check);
    expect(reason()).toBe(said.refused.checkFailed);

    answers[CHECK] = () => Response.json({ oldEmail: OLD, listing: PAGE, newEmail: NEW });
    await press(words.call.check);
    answers[PROPOSE] = problem(422, 'entry-call-wrong', { wrong: ['EMAIL_WRONG'] });
    await press(said.save);
    expect(heading()).toBe(said.formTitle);
    expect(status()).toBe(words.call.toCorrect);
    expect(valueOf(words.call.emailGiven)).toBe(' Reception@Harbour.example');
  });

  it.each([
    ['entry-change-waits', 409],
    ['entry-same-address', 409],
    ['entry-own-email', 409],
    ['entry-email-stopped', 409],
    ['entry-doubtful', 409],
    ['entry-no-address', 409],
    ['practice-not-checked', 403],
    ['practice-suspended', 403],
    ['product-off', 403],
    ['temporarily-unavailable', 503],
  ] as const)('says why it is refused, twice: %s', async (code, number) => {
    await review();
    answers[PROPOSE] = problem(number, code);
    await press(said.save);
    expect(reason()).toBe(said.refused[code]);
    expect(document.activeElement?.textContent).toBe(reason());
    await press(words.call.correct);
    expect(heading()).toBe(said.formTitle);
    answers[CHECK] = problem(number, code);
    await press(words.call.check);
    expect(reason()).toBe(said.refused[code]);
  });

  it('says when the next one is possible after too many', async () => {
    await review();
    answers[PROPOSE] = problem(429, 'entry-call-limit', { nextAt: '2026-12-25T01:00:00Z' });
    await press(said.save);
    expect(reason()).toMatch(/^Nothing was saved, because your practice recorded too many calls/);
  });

  it('shows how it stands when an earlier try had worked with other details', async () => {
    await review();
    answers[PROPOSE] = problem(409, 'form-used');
    answers[ENTRY] = proposed({ own: true });
    await press(said.save);
    await pass(0);
    expect(status()).toBe(said.refused['form-used']);
    expect(text()).toContain(said.proposed);
  });

  /** Whoever pressed had looked at another one, so nobody has compared the two that count. */
  it('shows how it stands when the old address was replaced meanwhile', async () => {
    await review();
    answers[PROPOSE] = problem(409, 'address-changed');
    const newer = 'newer@harbour.example';
    answers[ENTRY] = seen({ oldPractice: { ...HARBOUR, email: newer } });
    await press(said.save);
    await pass(0);
    expect(heading()).toBe('Old Practice');
    expect(status()).toBe(said.refused['address-changed']);
    expect(text()).toContain(newer);
    expect(text()).not.toContain(NEW);
    expect(bodies(PROPOSE)).toHaveLength(1);
  });

  it('marks the place where the new address only lacks something', async () => {
    await review('record@harbour.example');
    expect(text()).toContain(said.warning.lettersMissing);
    const place = document.querySelector('[data-place="missing"]');
    expect(place?.previousSibling?.textContent).toBe('record');
    expect(place?.nextSibling?.textContent).toBe('@harbour.example');
    // Whoever copies it gets the address, and nothing else.
    expect(place?.parentElement?.textContent).toBe('record@harbour.example');
  });

  it('leads there also from an address that was stopped', async () => {
    answers[ENTRY] = seen({
      oldPractice: { ...HARBOUR, email: undefined, emailState: 'NOT_CONFIRMED' },
      address: 'STOPPED',
    });
    await openEntry();
    expect(text()).toContain(words.call.stopped);
    await press(said.start);
    expect(heading()).toBe(said.formTitle);
    expect(text()).toContain(said.formHelpStopped);
  });

  it('is not offered before the practice is checked', async () => {
    answers[ENTRY] = seen({ address: 'STOPPED', missingChecks: ['ABN'] });
    await openEntry();
    expect(text()).toContain('Still missing: the ABN check.');
    expect(button(said.start)).toBeNull();
  });
});

describe('a proposed address', () => {
  const otherPractice = seen({ address: 'CHANGE_PROPOSED', changeProposed: true });

  it.each(['approve', 'reject'] as const)(
    'is decided by a second person in two presses: %s',
    async (step) => {
      answers[ENTRY] = proposed();
      await openEntry();
      expect(screen.getByRole('heading', { level: 2 }).textContent).toBe(named(said.waitingTitle));
      expect(text()).toContain('Bo Invented');
      expect(text()).toContain(said.approveHelp);
      expect(text()).toContain(said.mayCheck);
      expect(button(named(said.do.takeBack))).toBeNull();

      await press(named(said.do[step]));
      expect(document.activeElement?.textContent).toBe(effect(said.effect[step]));
      await press(named(said.keep));
      expect(document.activeElement).toBe(button(named(said.do[step])));
      expect(bodies(DECIDE)).toEqual([]);

      await press(named(said.do[step]));
      answers[DECIDE] = unreachable;
      await press(named(said.now[step]));
      expect(reason()).toBe(said.refused.failed);
      const state = step === 'approve' ? 'WAITS_FOR_SUPER_ADMIN' : 'REJECTED';
      answers[DECIDE] = proposed({ state, secondBy: 'Kim Invented' });
      await press(named(said.now[step]));
      const body = { approved: step === 'approve', pressedBy: EMAIL };
      expect(bodies(DECIDE)).toEqual([body, body]);
      expect(status()).toBe(said.done[state]);
      expect(text()).toContain(said.state[state]);
      expect(text()).toContain('Kim Invented');
      expect(button(named(said.do.approve))).toBeNull();
      expect(button(named(said.do.reject))).toBeNull();
    },
  );

  it.each(['WAITING', 'WAITS_FOR_SUPER_ADMIN'])(
    'can only be taken back by whoever proposed it: %s',
    async (state) => {
      answers[ENTRY] = proposed({ own: true, state });
      await openEntry();
      expect(button(named(said.do.approve))).toBeNull();
      expect(button(named(said.do.reject))).toBeNull();
      await press(named(said.do.takeBack));
      expect(text()).toContain(effect(said.effect.takeBack));
      answers[TAKE_BACK] = seen({ change: change({ own: true, state: 'TAKEN_BACK' }) });
      await press(named(said.now.takeBack));
      expect(bodies(TAKE_BACK)).toEqual([{ pressedBy: EMAIL }]);
      expect(status()).toBe(said.done.TAKEN_BACK);
      expect(button(said.start)).not.toBeNull();
    },
  );

  it.each([
    'second-person-needed',
    'entry-change-decided',
    'entry-doubtful',
    'only-filesacross-confirms',
  ] as const)('shows how it stands when nothing can be decided: %s', async (code) => {
    answers[ENTRY] = proposed();
    await openEntry();
    await press(named(said.do.approve));
    answers[DECIDE] = problem(409, code);
    answers[ENTRY] = seen({ change: change({ state: 'TIMED_OUT' }) });
    await press(named(said.now.approve));
    await pass(0);
    expect(status()).toBe(said.refused[code]);
    expect(text()).toContain(said.state.TIMED_OUT);
  });

  it('is for FilesAcross alone when only FilesAcross confirms', async () => {
    answers[ENTRY] = seen({
      ...{ address: 'CHANGE_PROPOSED', changeProposed: true },
      ...{ onlyFilesAcross: true, change: change() },
    });
    await openEntry();
    expect(button(/new address of/)).toBeNull();
  });

  it('can only be rejected while the Old Practice may be in the list twice', async () => {
    answers[ENTRY] = proposed({ possibleDuplicate: true });
    await openEntry();
    expect(text()).toContain(said.duplicate);
    expect(button(named(said.do.approve))).toBeNull();
    expect(button(named(said.do.reject))).not.toBeNull();
  });

  it('of another practice says only that there is one', async () => {
    answers[ENTRY] = otherPractice;
    await openEntry();
    expect(text()).toContain(said.proposed);
    expect(text()).not.toContain(NEW);
    expect(text()).not.toContain(said.proposedBy);
    expect(button(said.start)).toBeNull();
    expect(button(/new address of/)).toBeNull();
  });

  it.each([undefined, change({ own: true })])(
    'for an address that was stopped says both, and offers no other one',
    async (own) => {
      answers[ENTRY] = seen({
        oldPractice: { ...HARBOUR, email: undefined, emailState: 'NOT_CONFIRMED' },
        ...{ address: 'STOPPED', changeProposed: true, change: own },
      });
      await openEntry();
      expect(text()).toContain(said.proposedStopped);
      expect(text()).not.toContain(words.call.stopped);
      expect(button(said.start)).toBeNull();
      expect(button(named(said.do.takeBack)) !== null).toBe(own !== undefined);
    },
  );

  /** Every step closes when it is done, also for a proposal that stays on the page. */
  it.each([
    ['approve', DECIDE, 'WAITS_FOR_SUPER_ADMIN', false],
    ['approve', DECIDE, 'APPROVED', false],
    ['reject', DECIDE, 'REJECTED', false],
    ['takeBack', TAKE_BACK, 'TAKEN_BACK', true],
  ] as const)('leaves nothing to press after %s (%s, %s)', async (step, what, state, own) => {
    answers[ENTRY] = proposed({ own });
    await openEntry();
    await press(named(said.do[step]));
    const isWaiting = state === 'WAITS_FOR_SUPER_ADMIN';
    answers[what] = (isWaiting ? proposed : seen)(
      isWaiting ? { state } : { change: change({ own, state }) },
    );
    await press(named(said.now[step]));
    expect(status()).toBe(said.done[state]);
    expect(text()).toContain(said.state[state]);
    expect(button(named(said.now[step]))).toBeNull();
    expect(button(named(said.keep))).toBeNull();
    expect(text()).not.toContain(effect(said.effect[step]));
  });

  it('can still be rejected when its address belongs to the practice by now', async () => {
    answers[ENTRY] = proposed();
    await openEntry();
    await press(named(said.do.approve));
    answers[DECIDE] = problem(409, 'entry-own-email');
    await press(named(said.now.approve));
    expect(reason()).toBe(said.refused['entry-own-email']);
    await press(named(said.keep));
    expect(button(named(said.do.reject))).not.toBeNull();
  });

  it.each([
    ['its second person', { secondBy: 'Kim Invented' }, 'Kim Invented', undefined],
    ['somebody without a name', {}, words.call.somebody, undefined],
    [
      'FilesAcross after its second person',
      { secondBy: 'Kim Invented', decidedBySuperAdmin: true },
      words.call.filesAcross,
      'Kim Invented',
    ],
    ['FilesAcross alone', { decidedBySuperAdmin: true }, words.call.filesAcross, undefined],
  ])('says that it was rejected by %s', async (_, more, who, second) => {
    answers[ENTRY] = seen({ change: change({ state: 'REJECTED', ...more }) });
    await openEntry();
    expect(detail(said.rejectedBy)).toBe(who);
    expect(detail(said.secondPerson)).toBe(second);
  });

  it('is listed above the search, and opens the Old Practice', async () => {
    answers[WAITING] = unreachable;
    await open('/old-practices');
    expect(reason()).toBe(said.waitingFailed);
    answers[WAITING] = () => Response.json({ changes: [change()] });
    answers[ENTRY] = proposed();
    await press(said.again);
    expect(reason()).toBe('');
    expect(text()).toContain(said.waiting);
    expect(text()).toContain('Proposed by Bo Invented on');
    await press('Harbour Medical, Nowra, NSW');
    await pass(0);
    expect(button(named(said.do.approve))).not.toBeNull();
  });
});

describe('the proposals of all practices', () => {
  const ALL = 'GET directory/changes/waiting';
  const ENDED = 'GET directory/changes/ended';
  const DECIDE_ANY = 'POST directory/changes/practice-1/change-1/decide';
  const REVERSE = 'POST directory/changes/practice-1/change-1/reverse';
  const OWNER = 'owner@filesacross.example';
  const of = (one: object, more: object = {}) => ({
    ...{ practice: 'practice-1', practiceName: 'Proposing Clinic', change: one },
    ...{ requests: 4, practices: 3, sharedEmail: false },
    ...more,
  });
  const list =
    (changes: object[] = [], more = false) =>
    () =>
      Response.json({ changes, more });
  const approved = change({ state: 'APPROVED', endedAt: '2026-12-25T01:00:00Z' });

  beforeEach(() => {
    answers['GET session'] = session({ role: 'SUPER_ADMIN', email: OWNER });
    const noCalls = () => Response.json({ calls: [], more: false, onlyFilesAcross: false });
    answers['GET directory/calls/waiting'] = noCalls;
    answers['GET directory/calls'] = noCalls;
    answers[ALL] = list([of(change(), { sharedEmail: true })]);
    answers[ENDED] = list();
  });

  it('say who proposed them, how much they hold, and are decided here', async () => {
    await open('/old-practice-calls');
    expect(text()).toContain('Proposing Clinic');
    expect(text()).toContain('Requests: 4. Practices: 3.');
    expect(text()).toContain(said.warning.sharedEmail);
    await press(named(said.do.approve));
    answers[DECIDE_ANY] = problem(403, 'practice-suspended');
    await press(named(said.now.approve));
    expect(reason()).toBe(said.practices['practice-suspended']);
    answers[DECIDE_ANY] = () => Response.json(approved);
    answers[ALL] = list();
    answers[ENDED] = list([of(approved)]);
    await press(named(said.now.approve));
    await pass(0);
    expect(bodies(DECIDE_ANY)[1]).toEqual({ approved: true, pressedBy: OWNER });
    expect(document.activeElement?.textContent).toBe(said.done.APPROVED);
    expect(text()).toContain(said.practices.noneWaits);
    expect(text()).toContain(said.practices.sentToNew);
  });

  it('can be reversed after a look at what that does', async () => {
    answers[ALL] = list();
    answers[ENDED] = list([of(approved)]);
    await open('/old-practice-calls');
    await press(named(said.do.reverse));
    expect(screen.getByRole('heading', { level: 3 }).textContent).toBe(named(said.reverseQuestion));
    expect(document.activeElement?.textContent).toBe(effect(said.effect.reverse));
    const reversed = { ...approved, state: 'REVERSED' };
    answers[REVERSE] = () => Response.json(reversed);
    answers[ENDED] = list([of(reversed)]);
    await press(named(said.now.reverse));
    await pass(0);
    expect(bodies(REVERSE)).toEqual([{ pressedBy: OWNER }]);
    expect(document.activeElement?.textContent).toBe(said.done.REVERSED);
    expect(button(named(said.do.reverse))).toBeNull();
  });

  it('leave nothing to press after a decision, also when the lists fail to load', async () => {
    await open('/old-practice-calls');
    await press(named(said.do.reject));
    const rejected = change({ state: 'REJECTED', decidedBySuperAdmin: true });
    answers[DECIDE_ANY] = () => Response.json(rejected);
    answers[ENDED] = unreachable;
    await press(named(said.now.reject));
    await pass(0);
    expect(button(named(said.now.reject))).toBeNull();
    expect(text()).toContain(said.practices.noneWaits);
    answers[ALL] = list();
    answers[ENDED] = list([of(rejected)]);
    await press(said.again);
    expect(detail(said.rejectedBy)).toBe(words.call.filesAcross);
    expect(detail(said.secondPerson)).toBeUndefined();
  });

  it('are only looked at when their time is over', async () => {
    answers[ALL] = list([of(change({ state: 'TIMED_OUT' }))]);
    await open('/old-practice-calls');
    expect(text()).toContain(said.state.TIMED_OUT);
    expect(button(named(said.do.approve))).toBeNull();
    expect(button(named(said.do.reject))).toBeNull();
  });

  it('say after a reversal how much went to the wrong address', async () => {
    answers[ALL] = list();
    answers[ENDED] = list([of({ ...approved, state: 'REVERSED' })]);
    await open('/old-practice-calls');
    expect(detail(said.practices.sentToNew)).toBe('Requests: 4. Practices: 3.');
  });

  it('say why an address of the practice can only be rejected', async () => {
    await open('/old-practice-calls');
    await press(named(said.do.approve));
    answers[DECIDE_ANY] = problem(409, 'entry-own-email');
    await press(named(said.now.approve));
    expect(reason()).toBe(said.practices['entry-own-email']);
    await press(named(said.keep));
    expect(button(named(said.do.reject))).not.toBeNull();
  });

  it('are never approved by whoever proposed them', async () => {
    answers[ALL] = list([of(change({ own: true }))]);
    await open('/old-practice-calls');
    expect(button(named(said.do.approve))).toBeNull();
    expect(button(named(said.do.reject))).not.toBeNull();
  });

  it.each([
    ['not-found', 404, said.practices.gone],
    ['entry-change-decided', 409, said.refused['entry-change-decided']],
  ])('are loaded again when nothing can be decided: %s', async (code, number, why) => {
    await open('/old-practice-calls');
    await press(named(said.do.reject));
    answers[DECIDE_ANY] = problem(number, code);
    answers[ALL] = list();
    await press(named(said.now.reject));
    await pass(0);
    expect(reason()).toBe(why);
    expect(text()).toContain(said.practices.noneWaits);
  });

  it('are all within reach', async () => {
    answers[ALL] = list([of(change())], true);
    answers[ENDED] = list([of(change({ id: 'change-5', state: 'REJECTED' }))], true);
    await open('/old-practice-calls');
    answers[`${ALL}?before=change-1`] = unreachable;
    await press(said.practices.more);
    expect(reason()).toBe(said.practices.loadFailed);
    answers[`${ALL}?before=change-1`] = list([
      of(change({ id: 'change-2', oldPractice: { ...HARBOUR, name: 'Invented Second' } })),
    ]);
    await press(said.practices.more);
    expect(reason()).toBe('');
    expect(text()).toContain('Invented Second');
    expect(button(said.practices.more)).toBeNull();
    answers[`${ENDED}?before=change-5`] = list([
      of(change({ id: 'change-6', state: 'CANCELLED' })),
    ]);
    await press(said.practices.older);
    expect(text()).toContain(said.state.CANCELLED);
  });
});
