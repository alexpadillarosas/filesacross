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
  OPEN_ONE,
  PRACTICE,
  problem,
  requestIn,
  ROUND,
  type Answer,
  type Situation,
} from './testing/inventedRequests';

/** "Right patient" on the page of a Request (Story 4.8). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const AT = '2026-12-24T01:00:00Z';
const CONFIRM = `POST practices/${PRACTICE}/requests/one/right-patient`;
const [FIRST, SECOND] = ROUND.files as unknown as [object, object];
const done = (file: object, more: object = {}) => ({ ...file, firstDownloadedAt: AT, ...more });
const withFiles = (...files: object[]) => ({ rounds: [{ ...ROUND, files }] });

const TITLE = 'Do all these files belong to Quokka Inventedson?';
const YES = "Yes, all are Quokka Inventedson's";
const QUESTION = "Confirm all 2 files are Quokka Inventedson's?";
const NOW = 'Confirm and delete';
const BACK = 'Go back';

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
const focused = () => plain(document.activeElement?.textContent);
const headings = () =>
  [...document.querySelectorAll('h1, h2')].map((one) => plain(one.textContent));
const alerts = () =>
  [...document.querySelectorAll('[role=alert]')].map((one) => plain(one.textContent)).join('');
const confirms = () => asked.filter(({ what }) => what === CONFIRM);

async function open(more: object = {}, situation: Situation = 'toConfirm') {
  answers = { ...answers, ...answersIn(situation) };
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
const download = (file: string) => `POST practices/${PRACTICE}/requests/one/files/${file}/download`;
const given = json({ address: 'https://store.example/one', firstDownloadedAt: AT });
/** "Download" beside the file of this name. */
async function pressIn(name: string) {
  const row = [...document.querySelectorAll('li')].find(
    (one) => one.querySelector('button') && plain(one.textContent).startsWith(name),
  );
  const one = row?.querySelector('button');
  if (!one) {
    throw new Error(`There is no download of "${name}"`);
  }
  one.focus();
  fireEvent.click(one);
  await pass();
}
const saved: Answer = () => Promise.resolve(new Response(null, { status: 204 }));

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  forgetNotes();
  forgetMap();
  window.history.replaceState(null, '', '/requests/one');
  answers = { [CONFIRM]: saved };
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

describe('before every file was downloaded', () => {
  it('there is no button, and the files that are missing are named', async () => {
    await open({}, 'arrived');
    expect(headings()).toContain(TITLE);
    expect(text()).toContain("Answer only after you've opened and checked each one.");
    expect(text()).toContain("If a file is someone else's, don't confirm.");
    expect(text()).toContain('Download every file first. Still to download:Inventedson record.pdf');
    expect(text()).not.toContain('Still to download:Inventedson record.pdfQuokka scan.jpg');
    expect(button(YES)).toBeUndefined();
    expect(text()).not.toContain(words.right.ready);
  });

  it('the button comes with the last one, politely, and the focus stays', async () => {
    await open({}, 'arrived');
    answers[`POST practices/${PRACTICE}/requests/one/files/file-1/download`] = json({
      ...{ address: 'https://store.example/one', firstDownloadedAt: AT },
    });
    later('toConfirm');
    const region = [...document.querySelectorAll('[aria-live=polite]')];
    await press('Download');
    expect(button(YES)).toBeDefined();
    const said = [...document.querySelectorAll('[aria-live=polite]')].find(
      (one) => one.textContent === words.right.ready,
    );
    // It was there before, or nothing reads it aloud.
    expect(region).toContain(said);
    expect(focused()).toBe('Download');
    expect(text()).not.toContain('Still to download');
  });

  it('a blocked one is not among them, and does not hold it up', async () => {
    await open(withFiles(done(FIRST), { ...SECOND, blocked: true, firstDownloadedAt: undefined }));
    expect(text()).toContain(words.record.blocked);
    expect(text()).not.toContain('Still to download');
    expect(headings()).toContain(
      'Does the file that you can download belong to Quokka Inventedson?',
    );
    expect(text()).toContain(words.right.readyOfRest);
    expect(text()).not.toContain('Every file was downloaded');
    await press("Yes, it is Quokka Inventedson's");
    expect(headings()).toContain(
      "Confirm the file that can be downloaded is Quokka Inventedson's?",
    );
    expect(text()).toContain("We'll also delete 1 blocked file, which nobody can download.");
    await press(NOW);
    expect(confirms()[0]?.body).toMatchObject({ files: ['file-1', 'file-2'], blocked: ['file-2'] });
  });

  it('beside a blocked one, nothing is said about "all" files', async () => {
    const third = { ...SECOND, id: 'file-3', blocked: true };
    await open(withFiles(done(FIRST), { ...SECOND, firstDownloadedAt: undefined }, third));
    expect(headings()).toContain(
      'Do all the files that you can download belong to Quokka Inventedson?',
    );
    expect(text()).toContain(words.right.missingOfRest);
    later('toConfirm', withFiles(done(FIRST), done(SECOND), third));
    answers[download('file-2')] = given;
    await pressIn('Quokka scan.jpg');
    await press("Yes, all that can be downloaded are Quokka Inventedson's");
    expect(headings()).toContain(
      "Confirm the 2 files that can be downloaded are Quokka Inventedson's?",
    );
    expect(text()).toContain('you say that you opened every file that can be downloaded');
  });

  it('with only blocked ones, there is nothing to confirm', async () => {
    await open(withFiles({ ...FIRST, blocked: true }));
    expect(headings()).not.toContain(TITLE);
    expect(text()).not.toContain('belong to');
    expect(text()).toContain('We delete this file on 20 January 2027.');
    expect(text()).not.toContain('if nobody has confirmed');
  });

  it.each(['SENT', 'BEING_CHECKED', 'CLOSED'])('nor at %s', async (status) => {
    await open({ status });
    expect(text()).toContain('Inventedson record.pdf');
    expect(headings()).not.toContain(TITLE);
    expect(text()).toContain(
      'We delete these files on 20 January 2027. Download what you need before that day.',
    );
    expect(text()).not.toContain('if nobody has confirmed');
  });
});

it('each time that files came has its own day', async () => {
  await open({
    rounds: [
      { ...ROUND, id: 'round-2', round: 2, deletedOn: '2027-02-10', files: [done(SECOND)] },
      { ...ROUND, files: [done(FIRST), done(SECOND, { id: 'file-3' })] },
    ],
  });
  expect(text()).toContain(
    'We delete this file on 10 February 2027 if nobody has confirmed it by then.',
  );
  expect(text()).toContain(
    'We delete these files on 20 January 2027 if nobody has confirmed them by then.',
  );
  await press(YES);
  await press(NOW);
  expect(confirms()[0]?.body).toMatchObject({
    newest: 'round-2',
    files: ['file-2', 'file-1', 'file-3'],
  });
});

it('one whose time was over stands where it was, with its day', async () => {
  await open({
    rounds: [
      { ...ROUND, id: 'round-3', round: 3, files: [FIRST] },
      { ...ROUND, files: [{ ...SECOND, id: 'file-3' }] },
    ],
    ended: [{ at: AT, round: 2, files: 3, blocked: 1 }],
  });
  expect(text()).toMatch(
    /Inventedson record\.pdf.+3 files of round 2 were deleted on .*24 December 2026.*, because nobody confirmed them in time\. 1 of them was blocked because of a virus\..+Quokka scan\.jpg/,
  );
});

it('once nothing is left, it still says so until the files are complete', async () => {
  await open({ ended: [{ at: AT, round: 1, files: 2, blocked: 2 }] }, 'sent');
  expect(text()).toMatch(
    /2 files of round 1 were deleted on .+\. They were blocked because of a virus, so nobody could confirm them\./,
  );
});

describe('a file whose download failed', () => {
  it('must be downloaded again first, although somebody had it once', async () => {
    await open();
    expect(button(YES)).toBeDefined();
    answers[download('file-1')] = problem(503, 'store-unavailable');
    await pressIn('Inventedson record.pdf');
    expect(text()).toContain('Still to download:Inventedson record.pdf');
    expect(button(YES)).toBeUndefined();
    answers[download('file-1')] = given;
    await pressIn('Inventedson record.pdf');
    expect(text()).not.toContain('Still to download');
    expect(button(YES)).toBeDefined();
  });

  it('closes the question, also when the browser says it late', async () => {
    await open();
    answers[download('file-1')] = given;
    await pressIn('Inventedson record.pdf');
    await press(YES);
    expect(headings()).toContain(QUESTION);
    // Those of the tests before it can still be there.
    fireEvent.load([...document.querySelectorAll('iframe')].at(-1) ?? document.body);
    await pass();
    expect(headings()).not.toContain(QUESTION);
    expect(text()).toContain('Still to download:Inventedson record.pdf');
  });

  it('as one that is still asked for', async () => {
    await open();
    const answer = Promise.withResolvers<Response>();
    answers[download('file-2')] = () => answer.promise;
    await pressIn('Quokka scan.jpg');
    expect(text()).toContain('Still to download:Quokka scan.jpg');
    expect(button(YES)).toBeUndefined();
    answer.resolve(Response.json({ address: 'https://store.example/two', firstDownloadedAt: AT }));
    await pass();
    expect(button(YES)).toBeDefined();
  });
});

describe('the question', () => {
  it('says what is confirmed, and that it can not be undone', async () => {
    await open();
    await press(YES);
    expect(confirms()).toHaveLength(0);
    expect(focused()).toBe(QUESTION);
    expect(text()).toContain(
      "By confirming, you say that you opened every file and checked that it is Quokka Inventedson's. We'll record your name and the time.",
    );
    expect(text()).toContain(
      "We'll permanently delete them from FilesAcross, and nobody can undo that. Check that you've added them to the patient's record first.",
    );
    expect(text()).toContain('The signed form, the receipts and the history stay.');
    expect(text()).toContain(
      'If a download failed or stopped, download that file again before you confirm.',
    );
    expect(text()).not.toContain('blocked file');
    const group = document.activeElement?.closest('[role=group]');
    expect(group?.querySelectorAll('input, select')).toHaveLength(0);
    expect([...(group?.querySelectorAll('button') ?? [])].map((one) => one.textContent)).toEqual([
      NOW,
      BACK,
    ]);
  });

  it.each(['the button', 'Escape'])('goes away with %s, and the focus goes back', async (how) => {
    await open();
    await press(YES);
    if (how === 'Escape') {
      fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
      await pass();
    } else {
      await press(BACK);
    }
    expect(headings()).not.toContain(QUESTION);
    expect(focused()).toBe(YES);
    expect(confirms()).toHaveLength(0);
  });

  it('sends what the page showed, once', async () => {
    await open();
    const answer = Promise.withResolvers<Response>();
    answers[CONFIRM] = () => answer.promise;
    await press(YES);
    await press(NOW);
    await press('Confirming…');
    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    await press(BACK);
    expect(headings()).toContain(QUESTION);
    expect(confirms().map(({ body }) => body)).toEqual([
      {
        ...{ pressedBy: EMAIL, confirmed: true },
        ...{ newest: 'round-1', files: ['file-1', 'file-2'], blocked: [] },
      },
    ]);
    answer.resolve(new Response(null, { status: 204 }));
    await pass();
  });
});

describe('afterwards', () => {
  it('no name of a file stays, also before the page is loaded again', async () => {
    await open();
    answers[OPEN_ONE] = () => new Promise(() => undefined);
    await press(YES);
    await press(NOW);
    expect(text()).not.toContain('Inventedson record.pdf');
    expect(text()).not.toContain('Quokka scan.jpg');
    expect(document.body.innerHTML).not.toMatch(/record\.pdf|scan\.jpg/);
    expect(text()).toContain(words.right.done);
    expect(document.activeElement?.localName).toBe('h1');
    expect(button('Download')).toBeUndefined();
  });

  it('the page says who confirmed, and what stays', async () => {
    await open();
    later('complete');
    await press(YES);
    await press(NOW);
    expect(text()).toMatch(
      /Robin Reception confirmed the files on .+\. FilesAcross deletes its copies\. The signed form, the receipts and the history stay\./,
    );
  });

  it('it says so without a name that is not known', async () => {
    await open({ confirmed: { at: AT } }, 'complete');
    expect(text()).toContain('The files were confirmed on ');
  });

  it('nobody confirmed them, and the Old Practice can be phoned', async () => {
    await open({}, 'notCollected');
    expect(text()).toMatch(
      /Nobody confirmed the files in time, so we deleted them on .+\. If you still need them, phone Harbour Medical: [\d ()+]+\./,
    );
  });

  it('nobody could confirm them, because all were blocked', async () => {
    await open({ ended: [{ at: AT, round: 1, files: 2, blocked: 2 }] }, 'notCollected');
    expect(text()).toMatch(
      /We deleted the files on .+\. They were blocked because of a virus, so nobody could confirm them\. If you still need them, phone Harbour Medical: [\d ()+]+\./,
    );
    expect(text()).not.toContain('Nobody confirmed the files');
  });

  it('nobody confirmed them, and one was blocked', async () => {
    await open({ ended: [{ at: AT, round: 1, files: 2, blocked: 1 }] }, 'notCollected');
    expect(text()).toMatch(
      /Nobody confirmed the files .+ 1 of them was blocked because of a virus\./,
    );
  });
});

describe('when it is refused', () => {
  it('because a virus was found in one, the page says it before anybody asks again', async () => {
    const confirm = await refused(409, 'files-changed');
    later('toConfirm', withFiles(done(FIRST), done(SECOND, { blocked: true })));
    await confirm();
    expect(alerts()).toBe(words.right.otherFiles);
    expect(text()).toContain(words.record.blocked);
    expect(text()).toContain(words.record.blockedLate);
    expect(headings()).not.toContain(QUESTION);
    answers[CONFIRM] = saved;
    await press("Yes, it is Quokka Inventedson's");
    await press(NOW);
    expect(confirms().at(-1)?.body).toMatchObject({ blocked: ['file-2'] });
  });

  async function refused(status: number, code: string) {
    await open();
    answers[CONFIRM] = problem(status, code);
    await press(YES);
    return () => press(NOW);
  }

  it('because newer files came, they are shown first', async () => {
    const confirm = await refused(409, 'files-changed');
    const newer = { ...FIRST, id: 'file-9', name: 'Newer.pdf' };
    later('toConfirm', withFiles(done(FIRST), done(SECOND), newer));
    await confirm();
    expect(alerts()).toBe(words.right.newFiles);
    expect(focused()).toBe(words.right.newFiles);
    expect(text()).toContain('Still to download:Newer.pdf');
    expect(button(YES)).toBeUndefined();
    expect(headings()).not.toContain(QUESTION);
  });

  it('because one is gone, it says so', async () => {
    const confirm = await refused(409, 'files-changed');
    later('toConfirm', withFiles(done(FIRST)));
    await confirm();
    expect(alerts()).toBe(words.right.otherFiles);
  });

  it('because one was not downloaded, it is named', async () => {
    const confirm = await refused(409, 'files-not-downloaded');
    later('arrived');
    await confirm();
    expect(alerts()).toBe(words.right.refused['files-not-downloaded']);
    expect(text()).toContain('Still to download:Inventedson record.pdf');
  });

  it('because a colleague was first, the page shows that', async () => {
    const confirm = await refused(409, 'request-changed');
    later('complete');
    await confirm();
    expect(text()).toContain('Robin Reception confirmed the files');
    expect(headings()).not.toContain(QUESTION);
    expect(document.activeElement?.localName).toBe('h1');
  });

  it('because the receipt could not be stored, the question stays', async () => {
    const confirm = await refused(503, 'temporarily-unavailable');
    await confirm();
    expect(alerts()).toBe('Nothing was confirmed or deleted. Please try again.');
    expect(headings()).toContain(QUESTION);
    answers[CONFIRM] = saved;
    later('complete');
    await press(NOW);
    expect(confirms()).toHaveLength(2);
    expect(text()).toContain('Robin Reception confirmed the files');
  });

  it('because the practice is suspended, nothing was deleted', async () => {
    const confirm = await refused(403, 'practice-suspended');
    await confirm();
    expect(alerts()).toBe(words.right.refused['practice-suspended']);
  });
});

describe('without a clear answer', () => {
  const lost: Answer = () => Promise.reject(new TypeError('Failed to fetch'));

  it('it asks first, and it was confirmed', async () => {
    await open();
    answers[CONFIRM] = lost;
    later('complete');
    await press(YES);
    await press(NOW);
    expect(text()).toContain('Robin Reception confirmed the files');
    expect(alerts()).toBe('');
  });

  it('it says nothing until it knows', async () => {
    await open();
    answers[CONFIRM] = lost;
    const answer = Promise.withResolvers<Response>();
    answers[OPEN_ONE] = () => answer.promise;
    await press(YES);
    await press(NOW);
    expect(alerts()).toBe('');
    expect(headings()).toContain(QUESTION);
    answer.resolve(Response.json(requestIn('toConfirm')));
    await pass();
    expect(alerts()).toBe(words.right.refused['no-answer']);
    expect(headings()).not.toContain(QUESTION);
    expect(button(YES)).toBeDefined();
  });

  it('nor when the page can not be loaded again, until it can', async () => {
    await open();
    answers[CONFIRM] = lost;
    answers[OPEN_ONE] = lost;
    await press(YES);
    await press(NOW);
    expect(alerts()).toContain(words.right.unknown);
    later('complete');
    await press(words.right.again);
    expect(text()).toContain('Robin Reception confirmed the files');
  });
});

describe('the History', () => {
  const entry = (more: object) => ({
    history: [{ id: 'event', at: AT, changed: [], actor: 'JOB', ...more }],
  });

  it.each([
    [
      { event: 'RECEIVED_FILES_CONFIRMED', files: 2 },
      "Somebody in your practice confirmed that 2 files are Quokka Inventedson's. Every copy in FilesAcross is deleted.",
    ],
    [
      { event: 'RECEIVED_FILES_CONFIRMED', files: 2, blocked: 1 },
      'Every copy in FilesAcross is deleted. 1 more file was blocked because of a virus. Nobody confirmed it, and it is deleted too.',
    ],
    [
      { event: 'UNCONFIRMED_FILES_DELETED', files: 2, blocked: 2, round: 1 },
      '2 files were deleted when their time was over. They were blocked because of a virus, so nobody could confirm them.',
    ],
    [
      { event: 'UNCONFIRMED_FILES_DELETED', files: 1, blocked: 1, round: 2 },
      '1 file of round 2 was deleted when its time was over. It was blocked because of a virus, so nobody could confirm it.',
    ],
    [
      { event: 'UNCONFIRMED_FILES_DELETED', files: 3, blocked: 1, round: 1 },
      '3 files were deleted, because nobody confirmed them in time. 1 of them was blocked because of a virus.',
    ],
    [
      { event: 'UNCONFIRMED_FILES_DELETED', files: 1, round: 1 },
      '1 file was deleted, because nobody confirmed it in time.',
    ],
    [
      { event: 'UNCONFIRMED_FILES_DELETED', files: 3, round: 2 },
      '3 files of round 2 were deleted, because nobody confirmed them in time.',
    ],
    [
      { event: 'DELETION_WARNING_NOT_DELIVERED' },
      "An email that files will be deleted couldn't be delivered to your practice. They are deleted all the same when their time is over.",
    ],
    [
      { event: 'RECEIPT_NOT_DELIVERED', receipt: 'SENDING' },
      words.history.event.RECEIPT_NOT_DELIVERED,
    ],
    [
      { event: 'RECEIPT_NOT_DELIVERED', receipt: 'DELIVERY' },
      "The receipt that your practice confirmed the files couldn't be delivered to the Old Practice.",
    ],
    [
      { event: 'RECEIPT_NOT_DELIVERED', receipt: 'DELIVERY_COPY' },
      "The receipt that your practice confirmed the files couldn't be delivered to your practice.",
    ],
  ])('says it in words: %o', async (more, says) => {
    await open(entry(more), 'complete');
    expect(text()).toContain(says);
  });
});
