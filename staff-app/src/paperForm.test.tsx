import { act, cleanup, fireEvent, render } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { PaperPrint } from './features/requests/PaperPrint';
import { pagesOf } from './features/requests/PaperSheets';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  json,
  OPEN_ONE,
  PAPER,
  PRACTICE,
  problem,
  requestIn,
  saved,
  scanFile,
  scanIn,
  SITUATIONS,
  type Answer,
} from './testing/inventedRequests';

/** A form on paper: printing it, looking at its scan, and what somebody types from it. */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const P = `POST practices/${PRACTICE}/requests/one/paper-form`;
const LOOK = `${P}/look`;
const CONFIRM = `${P}/confirm`;
const PRINT = `${P}/print`;
const FORM = `GET practices/${PRACTICE}/signing-packs/pack/form`;
const NAME = 'Quokka Inventedson';
const HARBOUR = 'Harbour Medical';
const SIGNED_ALREADY = 'One of these Requests is signed already, so nobody can change the details.';

let answers: Record<string, Answer>;
let asked: { what: string; body: unknown }[];
let drawn: number;
let savedAs: string[];

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
/** Without the signs around a name that keep its direction. */
const plain = (one: { textContent: string }) => one.textContent.replaceAll(/[\u2066-\u2069]/g, '');
const text = () => plain(document.body);
const named = (kind: string, name: string) =>
  [...document.querySelectorAll<HTMLElement>(kind)].find((one) => plain(one).trim() === name);
const field = (name: string) => {
  const label = named('label', name);
  const control = label instanceof HTMLLabelElement ? label.control : undefined;
  if (!(control instanceof HTMLInputElement)) {
    throw new Error(`There is no field "${name}"`);
  }
  return control;
};
async function press(name: string) {
  const button = named('button', name);
  if (!button) {
    throw new Error(`There is no button "${name}"`);
  }
  fireEvent.click(button);
  await pass();
}
async function fill(name: string, value: string) {
  fireEvent.change(field(name), { target: { value } });
  await pass();
}
const reasons = () =>
  [...document.querySelectorAll('[role=alert]')].map((one) => plain(one)).filter(Boolean);
const times = (what: string) => asked.filter((one) => one.what === what).length;
const canConfirm = () => named('button', words.paper.confirm) !== undefined;
const request = (more: object = {}) =>
  requestIn('toSign', { patient: NAME, someoneElseSigns: false, ...more });
const { paperForm } = SITUATIONS.signedOnPaper;
const byHand = (more: object = {}) =>
  requestIn('signedOnPaper', {
    ...{ patient: NAME, paperForm: { ...paperForm, by: 'Second Person' } },
    ...more,
  });

/** Opens it anew. What is in "answers" counts before the ordinary answers. */
async function open(
  more: object = {},
  scan: object = scanIn({ file: scanFile(), lookedAt: true }),
  address = '/requests/one',
) {
  cleanup();
  answers = {
    ...answersIn('toSign'),
    [OPEN_ONE]: json(request(more)),
    [PAPER]: json(scan),
    ...answers,
  };
  window.history.replaceState(null, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
  await pass();
}
async function typeAll(version = '1') {
  await fill(words.paper.version, version);
  await fill(words.paper.signedOn, '20/12/2026');
}
const save = async () => {
  await press(words.paper.confirm);
  await pass();
};

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  answers = {};
  asked = [];
  drawn = 0;
  savedAs = [];
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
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
  URL.createObjectURL = () => 'blob:invented';
  URL.revokeObjectURL = () => undefined;
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    savedAs.push(this.download);
  });
  vi.stubGlobal('createImageBitmap', () =>
    Promise.resolve({ width: 40, height: 20, close: vi.fn() }),
  );
  const pen = { translate: vi.fn(), rotate: vi.fn(), drawImage: () => (drawn += 1) };
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(pen as never);
  server.mockImplementation(async (question) => {
    const what = `${question.method} ${question.url.replace(/^.*\/api\/staff\//, '')}`;
    asked.push({ what, body: JSON.parse((await question.clone().text()) || 'null') as unknown });
    const answer = answers[what];
    if (!answer) {
      throw new Error(`Not expected: ${what}`);
    }
    return answer(question);
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('what somebody types from the paper', () => {
  it('is never filled in or ticked beforehand, and is written nowhere in the browser', async () => {
    await open();
    const all = [...(field(words.paper.version).form?.querySelectorAll('input') ?? [])];
    expect(all.length).toBeGreaterThan(5);
    for (const one of all) {
      expect([one.type === 'checkbox' ? '' : one.value, one.checked]).toEqual(['', false]);
    }
    await typeAll('7391');
    await fill(words.paper.helper, 'Helper Unseen');
    expect(window.location.href).not.toMatch(/7391|Unseen/);
    expect(
      JSON.stringify([Object.entries(localStorage), Object.entries(sessionStorage)]),
    ).not.toMatch(/7391|Unseen/);
  });

  it.each([
    [
      { why: 'UNKNOWN' },
      'There is no version 5 of this form. Look at the number at the foot of the page again.',
    ],
    [
      { why: 'OLDER', newest: 6 },
      'The details have changed since version 5 was printed, so only version 6 counts now. Please print it and have it signed.',
    ],
    [
      { why: 'DETAILS_CHANGED' },
      'The details have changed since this form was printed. Please print the form again and have it signed.',
    ],
    [
      { why: 'GROWN_UP' },
      `${NAME} was 18 or older on the day of the signature, and this form was printed for somebody younger. Please print the form again and have it signed.`,
    ],
  ])('names what is wrong with the version: %o', async (more, expected) => {
    answers[CONFIRM] = problem(409, 'paper-version', more);
    await open();
    await typeAll(' 5 ');
    await save();
    expect(reasons()).toEqual([expected]);
    expect(field(words.paper.signedOn).value).toBe('20/12/2026');
  });

  it('says that nobody knows whether it was saved, and sends the same again', async () => {
    answers[CONFIRM] = () => Promise.reject(new TypeError('no line'));
    await open();
    await typeAll();
    await save();
    expect(reasons()).toEqual([words.paper.notSaved.failed]);
    expect(words.paper.notSaved.failed).toContain('That is safe');
    answers[CONFIRM] = saved;
    answers[OPEN_ONE] = json(byHand());
    await save();
    const bodies = asked.filter(({ what }) => what === CONFIRM).map(({ body }) => body);
    expect(bodies).toHaveLength(2);
    expect(bodies[1]).toEqual(bodies[0]);
    expect(text()).toContain(`The signed form for ${HARBOUR} is saved.`);
    expect(reasons()).toEqual([]);
  });

  it('asks how the Request stands when no answer came, and then says what is there', async () => {
    answers[CONFIRM] = problem(503, 'temporarily-unavailable');
    await open();
    await typeAll();
    answers[OPEN_ONE] = json(byHand());
    await save();
    expect(reasons()).toEqual([words.paper.ended['perhaps-saved']]);
    expect(text()).toContain('entered by Second Person.');
    expect(canConfirm()).toBe(false);
  });

  it('says that a colleague was faster, above what that one saved', async () => {
    answers[CONFIRM] = problem(409, 'request-changed');
    await open();
    await typeAll();
    answers[OPEN_ONE] = json(byHand());
    await save();
    expect(reasons()).toEqual([words.paper.ended['other-saved']]);
    const page = text();
    expect(page.indexOf(words.paper.ended['other-saved'])).toBeLessThan(
      page.indexOf('entered by Second Person.'),
    );
  });

  it('says that the Request changed while it still waits, and keeps what is right', async () => {
    answers[CONFIRM] = problem(409, 'request-changed');
    await open();
    await typeAll();
    answers[OPEN_ONE] = json(request({ someoneElseSigns: true }));
    await save();
    expect(reasons()).toEqual([words.paper.ended['request-changed']]);
    expect(field(words.signer.name).value).toBe('');
    expect(field(words.paper.version).value).toBe('1');
    expect(field(words.paper.signedOn).value).toBe('20/12/2026');
    // Gone with the next try.
    answers[CONFIRM] = problem(409, 'paper-version', { why: 'DETAILS_CHANGED' });
    await save();
    expect(reasons()).toEqual([words.paper.notSaved.version.DETAILS_CHANGED]);
  });

  it('names nobody when it was signed on a screen meanwhile', async () => {
    answers[CONFIRM] = problem(409, 'form-signed');
    await open();
    await typeAll();
    answers[OPEN_ONE] = json(requestIn('toSend', { patient: NAME }));
    await save();
    expect(reasons()).toEqual([
      'Nothing was saved, because the form was signed on a screen meanwhile. We deleted the scan.',
    ]);
  });

  it.each([true, false])(
    'speaks of the others only when one of them waits: %s',
    async (othersWait) => {
      answers[CONFIRM] = saved;
      await open();
      await typeAll();
      answers[OPEN_ONE] = json(byHand({ othersWait }));
      await save();
      expect(text()).toContain(`The signed form for ${HARBOUR} is saved.`);
      expect(text().includes(words.paper.others)).toBe(othersWait);
    },
  );

  it('says so when the server found something that this page does not know', async () => {
    answers[CONFIRM] = problem(422, 'paper-wrong', { wrong: ['SOMETHING_LATER'], who: [] });
    await open();
    await save();
    expect(reasons()).toEqual([words.paper.notSaved.unclear]);
  });
});

describe('once a part of the form is signed', () => {
  const CODE = `POST practices/${PRACTICE}/signing-packs/pack/form/code`;
  const EMAIL = `POST practices/${PRACTICE}/signing-packs/pack/form/email`;
  const links = () =>
    [...document.querySelectorAll('a')].filter((one) => one.textContent === words.signing.correct)
      .length;

  it.each([
    [false, false, `If somebody else signed for ${NAME}, correct the details of this Request`],
    [false, true, `If ${NAME} signed, correct the details of this Request first`],
    [
      true,
      false,
      `If somebody else signed for ${NAME}, this scan can't be used. ${SIGNED_ALREADY}`,
    ],
    [true, true, `If ${NAME} signed, this scan can't be used. ${SIGNED_ALREADY}`],
  ])('signed %s, somebody else signs %s', async (frozen, someoneElseSigns, expected) => {
    await open({ frozen, someoneElseSigns });
    expect(text()).toContain(expected);
  });

  it.each(['entry-rejected', 'entry-twice'] as const)(
    'nobody who confirms is told to correct it: %s',
    async (code) => {
      answers[CONFIRM] = problem(409, code);
      await open();
      await save();
      expect(reasons()).toEqual([words.paper.notSaved[code]]);
      answers[OPEN_ONE] = json(request({ frozen: true }));
      await open();
      await save();
      expect(reasons()).toEqual([words.paper.notSaved[`${code}-signed`]]);
      expect(reasons()[0]).toContain(SIGNED_ALREADY);
    },
  );

  it.each([
    ['rejected', { oldPractice: { ...request().oldPractice, rejected: true } }, 'rejected'],
    ['there twice', { twice: 'OPEN' }, 'twiceHere'],
  ] as const)('the page says what helps when its Old Practice is %s', async (_, more, key) => {
    await open(more);
    expect(text()).toContain(words.request.entry[key]);
    expect(links()).toBe(1);
    answers[OPEN_ONE] = json(request({ ...more, frozen: true }));
    await open();
    const instead = { rejected: 'rejectedSigned', twiceHere: 'twiceSigned' } as const;
    expect(text()).toContain(words.request.entry[instead[key]]);
    expect(links()).toBe(0);
  });

  it('what somebody said about the form leads to no correction', async () => {
    answers[FORM] = json({ stage: 'NOT_OPEN', correction: 'NAME' });
    await open();
    expect(links()).toBe(1);
    answers[OPEN_ONE] = json(request({ frozen: true }));
    await open();
    expect(links()).toBe(0);
    expect(text()).toContain(words.signing.closeInstead);
  });

  it.each(['entry-rejected', 'entry-twice'] as const)('no code and no email: %s', async (code) => {
    answers[CODE] = problem(409, code);
    answers[EMAIL] = problem(409, code);
    answers[FORM] = json({ stage: 'NOT_OPEN', canEmail: true });
    await open({ frozen: true });
    await press('Practice tablet');
    expect(reasons()).toEqual([words.signing.refused[`${code}-signed`]]);
    expect(links()).toBe(0);
    await press(words.emailForm.send);
    expect(reasons()).toContain(words.emailForm.refused[`${code}-signed`]);
  });

  it.each(['RETURNED', 'BLOCKED'] as const)('the emailed form that is %s', async (state) => {
    const emailed = { form: 'link', at: '2026-12-20T13:30:00Z', until: '2027-01-03', state };
    answers[FORM] = json({ stage: 'NOT_OPEN', canEmail: true, correction: 'NAME', emailed });
    await open({ frozen: true });
    expect(text()).toContain(words.emailForm.stuck[state]);
    expect(text()).not.toContain(words.emailForm.state[state]);
  });

  it('the check of the patient says what helps', async () => {
    await open({ canCheckPatient: true, frozen: true });
    expect(text()).toContain(words.patientCheck.differsWaiting);
    expect(text()).not.toContain(words.patientCheck.differs);
  });
});

describe('the scan', () => {
  const picture = scanFile({ kind: 'PNG' });
  const bytes: Answer = () => new Response('scan');

  it('counts as seen only once its picture is drawn', async () => {
    let arrives: (value: Response) => void = () => undefined;
    answers[LOOK] = () => new Promise((resolve) => (arrives = resolve));
    await open({}, scanIn({ file: picture }));
    await press(words.paper.show);
    // The server writes it down before the first byte leaves.
    answers[PAPER] = json(scanIn({ file: picture, lookedAt: true }));
    const before = times(PAPER);
    await pass(60_000);
    expect(times(PAPER)).toBeGreaterThan(before);
    expect(canConfirm()).toBe(false);
    arrives(new Response('scan'));
    await pass();
    await pass();
    expect(drawn).toBeGreaterThan(0);
    expect(canConfirm()).toBe(true);
  });

  it('that can not be drawn can be saved, and only then counts', async () => {
    vi.stubGlobal('createImageBitmap', () => Promise.reject(new Error('no picture')));
    answers[LOOK] = bytes;
    await open({}, scanIn({ file: picture }));
    await press(words.paper.show);
    await pass();
    expect(reasons()).toEqual([words.picture.failed]);
    expect(canConfirm()).toBe(false);
    await press(words.paper.savePicture);
    expect(savedAs).toEqual(['7KQ-4TX-form.png']);
    expect(canConfirm()).toBe(true);
  });

  it('of a PDF is saved, and never shown', async () => {
    answers[LOOK] = bytes;
    await open({}, scanIn({ file: scanFile() }));
    expect(canConfirm()).toBe(false);
    await press(words.paper.save);
    await pass();
    expect(savedAs).toEqual(['7KQ-4TX-form.pdf']);
    expect(document.querySelector('canvas, iframe, embed, object')).toBeNull();
    expect(canConfirm()).toBe(true);
  });

  it('needs no second look when this person had opened it before', async () => {
    await open({}, scanIn({ file: picture, lookedAt: true }));
    expect(canConfirm()).toBe(true);
  });

  it('can be saved as a picture after it was confirmed, too', async () => {
    answers[LOOK] = bytes;
    answers[OPEN_ONE] = json(byHand({ paperForm: { ...paperForm, kind: 'JPG' } }));
    await open();
    await press(words.paper.show);
    await pass();
    await press(words.paper.savePicture);
    expect(savedAs).toEqual(['7KQ-4TX-form.jpg']);
  });

  it('can not be attached here although a form can be printed, and the page says so first', async () => {
    await open({}, scanIn({ canAttach: false }));
    const page = text();
    expect(page).toContain(words.paper.noScans);
    expect(page.indexOf(words.paper.noScans)).toBeLessThan(page.indexOf(words.paper.printForm));
    expect(named('button', words.paper.attach)).toBeUndefined();
    answers[PAPER] = json(scanIn());
    await open();
    expect(text()).not.toContain(words.paper.noScans);
  });

  it('can be too slow for the line, and the page says so', async () => {
    answers[LOOK] = problem(503, 'temporarily-unavailable');
    await open({}, scanIn({ file: picture }));
    await press(words.paper.show);
    expect(reasons()).toEqual([words.paper.notOpened.failed]);
    expect(words.paper.notOpened.failed).toContain('the connection is too slow');
  });
});

describe('the form to print', () => {
  const paper = {
    ...{ reference: '7KQ-4TX', version: 3, title: 'Permission', practice: 'Invented Clinic' },
    practiceDetail: { label: 'Phone', value: '02 5550 1234' },
    ...{ intro: 'Read this.', detailsHeading: 'Details', agreeHeading: 'I agree' },
    details: [{ label: 'Name', value: NAME }],
    ...{ agree: `${HARBOUR} gives a copy.`, knowHeading: 'Good to know', know: ['It ends.'] },
    signing: {
      ...{ heading: 'To sign', lines: ['Name of the helper'], choices: [] },
      ...{ agreement: 'I have read this.', signature: 'Signature', date: 'Date' },
    },
    ...{ oldPractice: HARBOUR, place: 1, of: 3, next: 'two' },
  };
  const show = () => open({}, scanIn(), '/requests/one/form');

  it('says at the start how many there are, and each has its foot', async () => {
    answers[PRINT] = json(paper);
    await show();
    expect(text()).toContain('There are 3 forms to sign, one for each practice. This is number 1.');
    expect(text()).toContain('Reference 7KQ-4TX, version 3, page 1 of 1');
    expect(times(PRINT)).toBe(1);
  });

  it('is asked for once, also when what is around it is drawn again', async () => {
    answers[PRINT] = json(paper);
    const shown = (onSessionChanged: () => void) => (
      <PrimeReactProvider value={PRIMEREACT}>
        <BrowserRouter>
          <PaperPrint
            practice={PRACTICE}
            request="one"
            email="robin@clinic.example"
            onSessionChanged={onSessionChanged}
          />
        </BrowserRouter>
      </PrimeReactProvider>
    );
    const page = render(shown(() => undefined));
    await pass();
    page.rerender(shown(() => undefined));
    await pass();
    expect(times(PRINT)).toBe(1);
  });

  it.each([
    ['request-changed', 409],
    ['practice-not-checked', 403],
    ['entry-rejected', 409],
    ['entry-twice', 409],
    ['entry-rejected-signed', 409],
    ['entry-twice-signed', 409],
  ] as const)('says why there is none: %s', async (code, status) => {
    answers[PRINT] = problem(status, code);
    await show();
    expect(reasons()).toEqual([words.paper.notPrinted[code]]);
    expect(named('button', words.paper.print)).toBeUndefined();
  });

  it('counts as an opening, so there is an end to it', async () => {
    answers[PRINT] = problem(429, 'opening-limit', { nextAt: '2026-12-25T02:00:00Z' });
    await show();
    expect(reasons()).toHaveLength(1);
    expect(reasons()[0]).toContain('25 December');
  });

  it.each<[string, [number, boolean][], number[]]>([
    [
      'all on one',
      [
        [40, false],
        [60, false],
      ],
      [2],
    ],
    [
      'the last one goes on',
      [
        [60, false],
        [50, false],
      ],
      [1, 1],
    ],
    [
      'a heading goes with what follows',
      [
        [60, false],
        [10, true],
        [40, false],
      ],
      [1, 2],
    ],
    [
      'what is signed stays with its agreement',
      [
        [95, false],
        [3, true],
        [3, true],
        [3, false],
      ],
      [1, 3],
    ],
  ])('puts its parts on pages: %s', (_, blocks, expected) => {
    const sizes = blocks.map(([height, staysWithNext]) => ({ height, staysWithNext }));
    expect(pagesOf(sizes, 100)).toEqual(expected);
  });
});
