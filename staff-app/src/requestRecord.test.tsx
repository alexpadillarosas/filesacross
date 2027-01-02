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
import { sizeOf } from './shared/size';
import {
  answersIn,
  json,
  OPEN_ONE,
  PRACTICE,
  problem,
  REFERENCE,
  requestIn,
  ROUND,
  session,
  type Answer,
} from './testing/inventedRequests';

/** The files that a practice received, and their download (Story 4.7). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const AT = '2026-12-24T01:00:00Z';
const [FIRST, SECOND] = ROUND.files as unknown as [object, object];
const THIRD = { ...FIRST, id: 'file-3', name: 'Third.pdf', number: 3, savedAs: '7KQ-4TX-3.pdf' };
const download = (file: number) =>
  `POST practices/${PRACTICE}/requests/one/files/file-${String(file)}/download`;
const addressOf = (file: number) => `https://store.example/one?n=${String(file)}`;
const given = (file: number) => json({ address: addressOf(file), firstDownloadedAt: AT });

let answers: Record<string, Answer>;
let asked: string[];
/** What the browser was told to get, in turn. */
const frames = () => [...document.querySelectorAll('iframe')];
const followed = () => frames().map((frame) => frame.src);
/** The store gave a page and no file. */
async function getsAPage(place: number) {
  const frame = frames()[place];
  if (!frame) {
    throw new Error('There is no such frame');
  }
  fireEvent.load(frame);
  await pass();
}

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const text = () => document.body.textContent.replaceAll(/[\u2068\u2069]/g, '');
const buttons = (name: string) =>
  [...document.querySelectorAll('button')].filter((one) => one.textContent.trim() === name);
async function press(name: string, place = 0) {
  const button = buttons(name)[place];
  if (!button) {
    throw new Error(`There is no button "${name}"`);
  }
  button.focus();
  fireEvent.click(button);
  await pass();
  return button;
}
/** Its download waits until this is called. */
function held(
  file: number,
  body: object = { address: addressOf(file), firstDownloadedAt: AT },
  status = 200,
) {
  const answer = Promise.withResolvers<Response>();
  answers[download(file)] = () => answer.promise;
  return async () => {
    answer.resolve(Response.json(body, { status }));
    await pass();
  };
}
const downloads = () => asked.filter((what) => what.endsWith('/download'));
const live = () =>
  [...document.querySelectorAll('[aria-live=polite]')].map((one) => one.textContent).join('\n');
const alerts = () =>
  [...document.querySelectorAll('[role=alert]')].map((one) => one.textContent).join('');
const started = (name: string) =>
  `${name} was asked for. Look for it in the downloads of your browser. After you've added it to your practice software, delete the copy in your Downloads folder.`;

async function open(more: object = {}) {
  answers[OPEN_ONE] = json(requestIn('arrived', more));
  const page = render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
  return page;
}
const withFiles = (...files: object[]) => ({ rounds: [{ ...ROUND, files }] });

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  forgetNotes();
  forgetMap();
  window.history.replaceState(null, '', '/requests/one');
  answers = { ...answersIn('arrived'), [download(1)]: given(1), [download(2)]: given(2) };
  answers[download(3)] = given(3);
  asked = [];
  frames().forEach((frame) => {
    frame.remove();
  });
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
    asked.push(what);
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

describe('the files', () => {
  it('stand first, with everything that Staff need before they open one', async () => {
    await open();
    expect(document.querySelector('main h2')?.textContent).toMatch(
      /Quokka Inventedson.*'s record is here/,
    );
    expect(text()).toMatch(
      /Born 3 April 1961\. Sent by Rita Receptionist at Harbour Medical on 21 December 2026.* Full record\./,
    );
    expect(text()).toContain(
      "You need to check every file yourself. Our hints are only a help, and they can be wrong. A match doesn't prove that every page is Quokka Inventedson's. You're responsible for opening each file and checking the name and date of birth before adding it to their record.",
    );
    const rows = [...document.querySelectorAll('li')].filter((one) =>
      one.querySelector('bdi.font-semibold'),
    );
    expect(rows.map((one) => one.querySelector('bdi')?.textContent)).toEqual([
      'Inventedson record.pdf',
      'Quokka scan.jpg',
    ]);
    const [one, two] = rows.map((row) => row.textContent.replaceAll(/[\u2068\u2069]/g, ''));
    expect(one).toContain('(1.2 MB)');
    expect(one).toContain("Quokka Inventedson's name and date of birth match.");
    expect(one).toContain('Not downloaded yet');
    expect(one).toContain('Saves as 7KQ-4TX-1.pdf');
    expect(two).toContain('(1 KB)');
    expect(two).toMatch(/First downloaded on 21 December 2026/);
    expect(document.querySelectorAll('[role=dialog]')).toHaveLength(0);
  });

  it.each([
    ['MATCHED', "Quokka Inventedson's name and date of birth match."],
    [
      'DIFFERENT',
      "The date of birth matches, but the name is a little different. Harbour Medical said it's Quokka Inventedson's. Please check it.",
    ],
    [
      'NOT_FOUND',
      "We couldn't find Quokka Inventedson's name and date of birth. Harbour Medical said it's theirs. Check this one first.",
    ],
    [
      'NOT_READABLE',
      "We can't read this scan. Harbour Medical said it's Quokka Inventedson's. Please check it.",
    ],
  ])('have a hint that is only a hint: %s', async (compared, says) => {
    await open(withFiles({ ...FIRST, compared }));
    expect(text()).toContain(says);
    expect(buttons('Download')).toHaveLength(1);
  });

  it('say nothing about a hint or a kind that this page does not know', async () => {
    await open({
      rounds: [{ ...ROUND, kind: 'LATER', files: [{ ...FIRST, compared: 'LATER' }] }],
    });
    expect(text()).not.toContain('LATER');
    expect(buttons('Download')).toHaveLength(1);
  });

  it('name each file for a screen reader, with what to check', async () => {
    await open();
    expect(
      buttons('Download').map((one) => [
        one.getAttribute('aria-label')?.replaceAll(/[\u2068\u2069]/g, ''),
        document.getElementById(one.getAttribute('aria-describedby') ?? '')?.textContent,
      ]),
    ).toEqual(
      ['Inventedson record.pdf', 'Quokka scan.jpg'].map((name) => [
        `Download ${name}`,
        "Check the name and date of birth before adding this to the patient's record.",
      ]),
    );
  });

  it('with a virus are named, and nobody can download them', async () => {
    await open(withFiles(FIRST, { ...SECOND, blocked: true }));
    expect(text()).toContain(words.record.blocked);
    // Nothing else is said about what is in it.
    expect(text()).not.toContain('Check this one first');
    expect(buttons('Download')).toHaveLength(1);
    expect(buttons('Download all 2 files')).toHaveLength(0);
    // The History says "File 2 was downloaded", and the copy is still somewhere.
    expect(text()).toContain('File 2');
    expect(text()).toContain(
      "Somebody had downloaded it before that, so there can be a copy. Don't open it, and delete every copy.",
    );
  });

  it('with a virus that nobody had downloaded say nothing about a copy', async () => {
    await open(withFiles({ ...FIRST, blocked: true }));
    expect(text()).toContain(words.record.blocked);
    expect(text()).not.toContain('there can be a copy');
  });

  it('of several times each have their own line', async () => {
    const later = {
      ...ROUND,
      ...{ round: 3, receivedAt: AT, senderName: 'Later Sender', kind: 'SUMMARY' },
      leftOut: [{ why: 'VIRUS', count: 1 }],
    };
    await open({ rounds: [{ ...later, files: [THIRD] }, ROUND] });
    expect(text()).toMatch(/Sent by Later Sender at Harbour Medical on 24 December.* Summary\./);
    expect(text()).toMatch(/Sent by Rita Receptionist at Harbour Medical.* Full record\./);
    expect(buttons('Download all 3 files')).toHaveLength(1);
    // What is missing stands with the time that it is missing of.
    const says = 'Incomplete: 1 file was left out: 1 with a virus.';
    const [before, after, ...more] = text().split(says);
    expect(more).toHaveLength(0);
    expect(before).toContain('Later Sender');
    expect(before).not.toContain('Rita Receptionist');
    expect(after).toContain('Rita Receptionist');
    // As the History says it.
    expect(text()).toContain('File 3 of round 3');
    expect(text()).toContain('File 1Quokka');
  });

  it.each(['RECEIVED', 'SENT'])(
    'say what is missing, once, in every status: %s',
    async (status) => {
      const leftOut = [
        { why: 'PASSWORD', count: 2 },
        // Only a later release knows why.
        { count: 1 },
      ];
      await open({
        ...{ status, received: status === 'RECEIVED' ? { at: AT, files: 2, leftOut } : undefined },
        rounds: [{ ...ROUND, leftOut }],
      });
      const says = 'Incomplete: 3 files were left out: 2 with a password and 1 for another reason.';
      expect(text().split(says)).toHaveLength(2);
      expect(text()).not.toContain('files received on');
    },
  );

  it('stand below the next step once the Request went on', async () => {
    await open({ status: 'SENT' });
    const headings = [...document.querySelectorAll('main h2')].map((one) => one.textContent);
    expect(headings[0]).not.toContain('record is here');
    expect(headings.some((one) => one.includes('record is here'))).toBe(true);
  });

  it('are in words that no title, address or storage of the browser has', async () => {
    await open();
    await press('Download');
    await pass(2000);
    const kept = JSON.stringify([
      Object.entries(localStorage),
      Object.entries(sessionStorage),
      window.history.state,
      window.location.href,
      document.title,
      followed(),
    ]);
    expect(kept).not.toMatch(/Quokka|Inventedson|Rita|1961|record\.pdf/);
    expect([...document.querySelectorAll('[title]')]).toHaveLength(0);
  });
});

describe('one file', () => {
  it('is asked for, then saved by the browser, and the reminder stays', async () => {
    await open();
    // What the server has just said is there before the page is loaded again.
    answers[OPEN_ONE] = () => Promise.withResolvers<Response>().promise;
    const button = await press('Download');
    expect(downloads()).toEqual([download(1)]);
    expect(followed()).toEqual([addressOf(1)]);
    // Nobody sees or reaches it, and the store doesn't hear of this page.
    expect(frames().map((one) => [one.hidden, one.referrerPolicy])).toEqual([
      [true, 'no-referrer'],
    ]);
    expect(live()).toContain(started('7KQ-4TX-1.pdf'));
    expect(document.activeElement).toBe(button);
    expect(text()).toMatch(/First downloaded on 24 December 2026/);
    await pass(60_000);
    expect(live()).toContain(started('7KQ-4TX-1.pdf'));
    expect(document.activeElement).toBe(button);
    const record = [...document.querySelectorAll('main section')]
      .map((one) => one.textContent)
      .findLast((one) => one.includes('record is here'));
    expect(record).toContain('Downloads folder');
    expect(record).not.toMatch(/finished|safe\b/i);
  });

  it('is asked for once, however often somebody presses', async () => {
    const first = held(1);
    await open();
    await press('Download');
    await press('Download');
    expect(downloads()).toHaveLength(1);
    await first();
    await pass(1500);
    await press('Download');
    expect(downloads()).toHaveLength(2);
  });

  it('comes after the one before, when two are pressed', async () => {
    const first = held(1);
    await open();
    await press('Download', 0);
    await press('Download', 1);
    expect(downloads()).toEqual([download(1)]);
    expect(live()).toContain('Waiting for its turn');
    await first();
    expect(followed()).toEqual([addressOf(1), addressOf(2)]);
  });

  it.each([
    [503, 'temporarily-unavailable', {}, words.record.refused.failed],
    [500, 'internal-error', {}, words.record.refused.failed],
    [403, 'practice-suspended', {}, "This isn't possible, because your practice is suspended."],
    [
      429,
      'too-many-downloads',
      { nextAt: '2026-12-24T04:05:00Z' },
      "This request's files were downloaded very often today. You can download them again from 3:05 pm on 24 December 2026.",
    ],
  ])('says why it does not come: %i %s', async (status, code, more, says) => {
    answers[download(1)] = problem(status, code, more);
    await open();
    await press('Download');
    await pass(1000);
    expect(alerts().replaceAll('\u202f', ' ')).toBe(says);
    expect(followed()).toHaveLength(0);
    expect(live()).not.toContain('was asked for');
  });

  it('is asked for once more by itself when colleagues download at the same moment', async () => {
    const busy = problem(503, 'temporarily-unavailable');
    answers[download(1)] = (request) =>
      downloads().length === 1 ? busy(request) : given(1)(request);
    await open();
    await press('Download');
    await pass(999);
    expect(downloads()).toHaveLength(1);
    await pass(1);
    expect(downloads()).toHaveLength(2);
    expect(followed()).toEqual([addressOf(1)]);
    expect(alerts()).toBe('');
  });

  it('without an answer can be in the History all the same', async () => {
    answers[download(1)] = () => Promise.reject(new TypeError('no network'));
    await open();
    await press('Download');
    expect(alerts()).toBe(
      "No answer came, so this file wasn't downloaded. The History can have a download all the same. Please try again.",
    );
    expect(followed()).toHaveLength(0);
  });

  it('that the store gives a page for is not one that was asked for any more', async () => {
    await open();
    await press('Download');
    await getsAPage(0);
    expect(alerts()).toBe(
      "Your browser couldn't get this file, so it wasn't downloaded. The History has a download all the same. Please try again.",
    );
    expect(live()).not.toContain('was asked for');
    expect(frames()).toHaveLength(0);
  });

  it('is not said to have failed because of an earlier address', async () => {
    let times = 0;
    answers[download(1)] = () => {
      times++;
      const address = `${addressOf(1)}&time=${String(times)}`;
      return Promise.resolve(Response.json({ address, firstDownloadedAt: AT }));
    };
    await open();
    await press('Download');
    await press('Download');
    expect(frames()).toHaveLength(2);
    await getsAPage(0);
    expect(alerts()).toBe('');
    await getsAPage(0);
    expect(alerts()).toBe(words.record.refused['not-saved']);
  });

  it('says why when another one that it waited for was refused', async () => {
    const first = held(1, { code: 'practice-suspended' }, 403);
    await open();
    await press('Download', 0);
    await press('Download', 1);
    await first();
    expect(downloads()).toEqual([download(1)]);
    const says = "This isn't possible, because your practice is suspended.";
    expect(alerts()).toBe(says + says);
  });

  it('that is gone is said, and the page shows what is there now', async () => {
    answers[download(1)] = problem(404, 'not-found');
    await open();
    answers[OPEN_ONE] = json(requestIn('arrived', withFiles(SECOND)));
    await press('Download');
    expect(alerts()).toBe(words.record.gone);
    expect(text()).not.toContain('Inventedson record.pdf');
    expect(buttons('Download')).toHaveLength(1);
    // Its button had the focus.
    expect(document.activeElement?.textContent).toContain('record is here');
    // It is old news at the next press.
    await press('Download');
    expect(followed()).toEqual([addressOf(2)]);
    expect(alerts()).toBe('');
  });

  it('that was the only one and is gone is said too', async () => {
    answers[download(1)] = problem(404, 'not-found');
    await open(withFiles(FIRST));
    answers[OPEN_ONE] = json(requestIn('arrived', { rounds: [] }));
    await press('Download');
    expect(alerts()).toBe(words.record.gone);
    expect(document.activeElement?.textContent).toBe(words.record.gone);
  });

  it('is never saved for somebody who left the page or is somebody else by now', async () => {
    const first = held(1);
    const page = await open();
    await press('Download');
    page.unmount();
    await first();
    await pass(5000);
    expect(followed()).toHaveLength(0);
    answers[download(1)] = problem(404, 'not-found');
    await open();
    answers['GET session'] = session({ email: 'other@clinic.example' });
    await press('Download');
    await pass(5000);
    expect(followed()).toHaveLength(0);
    expect(live()).not.toContain('was asked for');
  });
});

describe('all files', () => {
  const ALL = 'Download all 3 files';
  const three = () => open(withFiles(FIRST, SECOND, THIRD));

  it('come one after the other, and one message at the end counts them', async () => {
    const second = held(2);
    const third = held(3);
    await three();
    expect(text()).toContain(words.record.several);
    const button = await press(ALL);
    expect(button.textContent).toBe('Stop');
    expect(followed()).toHaveLength(1);
    expect(text()).toContain('Waiting for its turn');
    await second();
    expect(followed()).toHaveLength(2);
    // Each says it beside the file, and a screen reader isn't interrupted each time.
    expect(text()).toContain(started('7KQ-4TX-1.pdf'));
    expect(live()).not.toContain('was asked for');
    await third();
    expect(followed()).toEqual([1, 2, 3].map(addressOf));
    expect(live()).toContain(
      "3 files were asked for. Look for them in the downloads of your browser. After you've added them to your practice software, delete the copies in your Downloads folder.",
    );
    expect(button.textContent).toBe(ALL);
    expect(document.activeElement).toBe(button);
  });

  it('go on when one fails, which says why', async () => {
    answers[download(2)] = problem(503, 'temporarily-unavailable');
    await three();
    await press(ALL);
    await pass(3000);
    expect(followed()).toEqual([1, 3].map(addressOf));
    expect(text()).toContain(words.record.refused.failed);
    expect(live()).toContain(
      "2 files were asked for. Look for them in the downloads of your browser. After you've",
    );
    expect(live()).toContain("1 file wasn't downloaded.");
  });

  it.each([
    [403, 'practice-suspended', {}],
    [429, 'too-many-downloads', { nextAt: '2026-12-24T04:05:00Z' }],
    [401, 'not-signed-in', {}],
  ])('end when the others would be refused too: %i %s', async (status, code, more) => {
    answers[download(2)] = problem(status, code, more);
    await three();
    await press(ALL);
    await pass(5000);
    expect(downloads()).toEqual([download(1), download(2)]);
    expect(text()).not.toContain('Waiting for its turn');
  });

  it('end after three failures of the store in a row, and say so', async () => {
    const five = [1, 2, 3, 4, 5].map((number) => ({
      ...FIRST,
      number,
      id: `file-${String(number)}`,
    }));
    for (const { number } of five) {
      answers[download(number)] = problem(503, 'temporarily-unavailable');
    }
    answers[download(2)] = given(2);
    const six = { ...FIRST, number: 6, id: 'file-6' };
    await open(withFiles(...five, six));
    await press('Download all 6 files');
    await pass(20_000);
    // The second one worked, so they are counted from there. Each is asked for twice.
    expect(new Set(downloads())).toEqual(new Set([1, 2, 3, 4, 5].map(download)));
    expect(live()).toContain("5 files weren't downloaded.");
    expect(live()).toContain(
      "We stopped, because we can't reach the files right now. Please try again later.",
    );
    expect(text()).not.toContain('Waiting for its turn');
  });

  it('count one that the store gave a page for as missing', async () => {
    await three();
    await press(ALL);
    await getsAPage(1);
    expect(live()).toContain('2 files were asked for.');
    expect(live()).toContain("1 file wasn't downloaded.");
  });

  it('say beside each why it was not asked for any more', async () => {
    answers[download(1)] = problem(429, 'too-many-downloads', { nextAt: '2026-12-24T04:05:00Z' });
    await three();
    await press(ALL);
    expect(text().split("This request's files were downloaded very often today.")).toHaveLength(4);
    expect(live()).toContain("3 files weren't downloaded.");
  });

  it('end with "Stop", and what was not asked for is not recorded', async () => {
    const first = held(1);
    await three();
    await press(ALL);
    await press('Stop');
    await first();
    expect(downloads()).toEqual([download(1)]);
    expect(live()).toContain("2 files weren't downloaded.");
    answers[download(1)] = given(1);
    await press(ALL);
    await pass(5000);
    expect(downloads()).toHaveLength(4);
  });

  it('end when somebody leaves the page', async () => {
    const first = held(1);
    const page = await three();
    await press(ALL);
    page.unmount();
    await first();
    expect(downloads()).toEqual([download(1)]);
  });

  it('wait while one of them is on its way', async () => {
    answers[download(1)] = () => Promise.withResolvers<Response>().promise;
    await three();
    await press('Download');
    await press(ALL);
    expect(downloads()).toHaveLength(1);
    expect(buttons('Stop')).toHaveLength(0);
  });

  it('have no button of their own when there is only one', async () => {
    await open(withFiles(FIRST));
    expect(text()).not.toMatch(/Download all|several files/);
  });
});

describe('beside the Map', () => {
  it('names nobody while names are hidden, and says how many there are', async () => {
    localStorage.setItem('hide-names', 'yes');
    window.history.replaceState(null, '', '/map/one');
    await open();
    expect(text()).toContain('2 files received on');
    expect(text()).not.toMatch(/Quokka|Inventedson|Rita/);
    await press(words.map.panel.details);
    expect(text()).toContain('Inventedson record.pdf');
    expect(text()).not.toContain('2 files received on');
    expect(text()).toContain(REFERENCE);
  });

  it('goes on with all files when somebody hides the names meanwhile', async () => {
    window.history.replaceState(null, '', '/map/one');
    const first = held(1);
    await open();
    await press('Download all 2 files');
    await press(words.requests.hideNames);
    await first();
    expect(followed()).toEqual([1, 2].map(addressOf));
  });
});

it('gives sizes as Windows does', () => {
  expect(
    [0, 900, 1_047_000, 1_048_575, 1_258_291, 524_288_000].map((size) => sizeOf(size, 'en-AU')),
  ).toEqual(['1 KB', '1 KB', '1,022 KB', '1 MB', '1.2 MB', '500 MB']);
});
