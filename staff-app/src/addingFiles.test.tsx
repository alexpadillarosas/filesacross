import { act, cleanup, fireEvent, render } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { asServer } from '../../config/asServer';
import staffApi from '../../server/openapi/staff.json';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { forgetNotes } from './features/requests/keptNote';
import './i18n';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  json,
  map,
  ON_MAP,
  OPEN_ONE,
  PRACTICE,
  problem,
  requestIn,
  rowOf,
  saved,
  SITUATIONS,
  type Answer,
} from './testing/inventedRequests';

/** A file is missing in what the practice has, and the Old Practice can add it (Story 4.13). */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const AT = '2026-12-24T01:00:00Z';
const LATER = '2026-12-24T02:00:00Z';
const [ROUND] = SITUATIONS.canBeAdded.rounds;
const NEW_FILE = { ...ROUND.files[0], id: 'file-3', number: 3, firstDownloadedAt: undefined };
const CAN_ADD = 'Harbour Medical can add the missing file until the end of 30 December 2026.';
const WARNING =
  "New files are being checked. If you go on, we delete them, and you won't get them.";
const WAIT = 'Wait for the files';
const GO_ON = 'Delete them and go on';
const canAdd = (more: object = {}) => ({ adding: { ...SITUATIONS.canBeAdded.adding, ...more } });
const checking = (sentAt = AT, more: object = {}) => ({
  adding: { until: '2026-12-30', sentAt, files: 1, missing: 1, lost: false, ...more },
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
    throw new Error(`There is no button "${name}" in: ${text()}`);
  }
  one.focus();
  fireEvent.click(one);
  await pass();
}
const focused = () => plain(document.activeElement?.textContent);
const loads = () => asked.filter(({ what }) => what === OPEN_ONE).length;

async function open(more: object = {}) {
  answers = { ...answersIn('canBeAdded'), ...answers };
  answers[OPEN_ONE] = json(requestIn('canBeAdded', more));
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
const later = (more: object = {}) => {
  answers[OPEN_ONE] = json(requestIn('canBeAdded', more));
};

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  sessionStorage.clear();
  forgetNotes();
  forgetMap();
  window.history.replaceState(null, '', '/requests/one');
  answers = {};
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
    return asServer(staffApi, request, await answer(request));
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  server.mockReset();
  vi.useRealTimers();
});

describe('what the page says', () => {
  it.each<[string, object, string]>([
    ['one file', canAdd(), CAN_ADD],
    [
      'several files',
      canAdd({ missing: 2 }),
      'Harbour Medical can add the missing files until the end of 30 December 2026.',
    ],
    [
      'locked',
      canAdd({ stopped: 'LOCKED' }),
      'Nobody can add the missing file until you unlock the link. After that, Harbour Medical can do it until the end of 30 December 2026.',
    ],
    [
      'on hold',
      canAdd({ stopped: 'ON_HOLD', missing: 2 }),
      'Nobody can add the missing files until the email address of Harbour Medical is settled, because the link is on hold. After that, Harbour Medical can do it at least until the end of 30 December 2026.',
    ],
    ['one that is being checked', checking(), 'Harbour Medical sent 1 more file on '],
    ['two that are being checked', checking(AT, { files: 2 }), 'Harbour Medical sent 2 more files'],
    [
      'an end of the link that took them away',
      { adding: { files: 0, missing: 1, lost: true } },
      "Harbour Medical sent more files, but its link ended before they were checked. We deleted them, so you won't get them.",
    ],
  ])('%s', async (_, more, sentence) => {
    await open(more);
    expect(text()).toContain(sentence);
    // Nobody hears that something can be done that can't.
    expect(text().includes(CAN_ADD)).toBe(sentence === CAN_ADD);
  });

  it('the time itself on the last day', async () => {
    await open(canAdd({ untilAt: '2026-12-30T03:15:00Z' }));
    expect(text()).toMatch(/can add the missing file until [^.]*30 [^.]*2:15/);
    expect(text()).not.toContain('the end of 30 December');
  });

  it.each<[string, object, string]>([
    [
      'refused',
      { notAccepted: { reasons: [{ why: 'PASSWORD', count: 1 }], told: 'EMAILED' } },
      "A file that Harbour Medical added later wasn't accepted: ",
    ],
    [
      'without an answer',
      { deleted: { why: 'NO_ANSWER', told: 'EMAILED' } },
      'Nobody answered in time what was asked about the files that Harbour Medical added later, so those were deleted.',
    ],
    [
      'not checked in time',
      { deleted: { why: 'LATE', told: 'EMAILED' } },
      "The check of the files that Harbour Medical added later wasn't finished in time, so those were deleted.",
    ],
    [
      'taken back',
      { takenBack: 'CANCELLED' },
      'Harbour Medical stopped sending more files and took them back.',
    ],
    [
      "someone else's",
      { takenBack: 'NOT_THEIRS' },
      "Harbour Medical removed the files that it added later, because they were someone else's.",
    ],
  ])('an addition that did not arrive: %s', async (_, more, sentence) => {
    await open({ ...more, ...canAdd() });
    expect(text()).toContain(sentence);
    expect(text()).toContain(CAN_ADD);
    expect(text()).not.toContain('with this link any more');
    cleanup();
    await open({ ...more, adding: undefined });
    expect(text()).toContain(sentence);
    expect(text()).toContain(
      "Harbour Medical can't add the missing file with this link any more. If you still need it, ask for more files.",
    );
    // It isn't about what the practice has.
    expect(text()).toContain('Inventedson record.pdf');
  });

  it('"Incomplete" stays only as long as nothing came after it', async () => {
    await open();
    expect(text()).toContain('Incomplete:');
    cleanup();
    await open({
      rounds: [{ ...ROUND, id: 'round-2', round: 2, leftOut: [], files: [] }, ROUND],
      received: { at: AT, files: 1, leftOut: [] },
      adding: undefined,
    });
    expect(text()).not.toContain('Incomplete:');
    expect(text()).toContain('1 file was left out. More files came later.');
    expect(text()).not.toContain('complete');
    cleanup();
    const leftOut = ROUND.leftOut;
    await open({
      rounds: [{ ...ROUND, id: 'round-2', round: 2, files: [] }, ROUND],
      received: { at: AT, files: 1, leftOut },
    });
    expect(text()).not.toContain('More files came later.');
  });
});

describe.each([
  {
    what: 'Right patient',
    path: `POST practices/${PRACTICE}/requests/one/right-patient`,
    start: async () => {
      await press("Yes, all are Quokka Inventedson's");
    },
    last: 'Confirm and delete',
    ends: "After this, Harbour Medical can't add the missing file any more.",
    more: '',
    gone: 'New files have arrived. Please check them first.',
    back: "More files were being checked, but they didn't arrive. Nothing was confirmed or deleted.",
  },
  {
    what: 'Ask for more files',
    path: `POST practices/${PRACTICE}/requests/one/more-files`,
    start: async () => {
      await press('Ask for more files');
      const label = [...document.querySelectorAll('label')].find(
        (one) => plain(one.textContent).trim() === 'What is missing?',
      );
      fireEvent.change(label?.control as HTMLTextAreaElement, { target: { value: 'Page 2' } });
      await pass();
    },
    last: 'Send',
    ends: undefined,
    more: 'The link that Harbour Medical has now closes, and it gets a new one by email.',
    gone: 'missing files were being checked. That is over now.',
    back: 'missing files were being checked. That is over now.',
  },
])('$what', ({ path, start, last, ends, more, gone, back }) => {
  const sentTimes = () =>
    asked
      .filter(({ what }) => what === path)
      .map(({ body }) => (body as { endsAdditions?: string }).endsAdditions);

  it('says what it ends, and has no warning when nothing is being checked', async () => {
    answers[path] = saved;
    await open(canAdd());
    await start();
    expect(text().includes("can't add the missing file any more")).toBe(ends !== undefined);
    expect(text()).toContain(ends ?? 'The old link stops working.');
    expect(text()).not.toContain(WARNING);
    await press(last);
    expect(sentTimes()).toEqual([undefined]);
  });

  it('warns first, and to wait is the first answer', async () => {
    answers[path] = saved;
    await open(checking());
    await start();
    expect(text()).toContain(WARNING);
    expect(text()).toContain(more);
    expect(button(last)).toBeUndefined();
    const names = [...document.querySelectorAll('button')].map((one) => plain(one.textContent));
    expect(names.indexOf(WAIT)).toBeLessThan(names.indexOf(GO_ON));
    await press(WAIT);
    expect(text()).not.toContain(WARNING);
    expect(sentTimes()).toEqual([]);
    await start();
    await press(GO_ON);
    expect(sentTimes()).toEqual([AT]);
  });

  it('warns when the server knows first, and then names what it is about', async () => {
    answers[path] = problem(409, 'additions-running');
    await open(canAdd());
    await start();
    later(checking());
    await press(last);
    expect(text()).toContain(WARNING);
    expect(focused()).toBe(WAIT);
    answers[path] = saved;
    await press(GO_ON);
    expect(sentTimes()).toEqual([undefined, AT]);
  });

  it('warns again about what was sent meanwhile', async () => {
    answers[path] = problem(409, 'additions-running');
    await open(checking());
    await start();
    later(checking(LATER));
    await press(GO_ON);
    expect(text()).toContain(WARNING);
    await press(GO_ON);
    expect(sentTimes()).toEqual([AT, LATER]);
  });

  it('keeps the warning and the focus while it runs', async () => {
    const answer = Promise.withResolvers<Response>();
    answers[path] = () => answer.promise;
    await open(checking());
    await start();
    await press(GO_ON);
    expect(text()).toContain(WARNING);
    expect(focused()).toBe(GO_ON);
    await press(GO_ON);
    expect(sentTimes()).toEqual([AT]);
    answer.resolve(new Response(null, { status: 204 }));
    await pass();
  });

  it('keeps the warning without an answer, and repeats the same', async () => {
    answers[path] = () => Promise.reject(new TypeError('No network'));
    await open(checking());
    await start();
    const loaded = Promise.withResolvers<Response>();
    answers[OPEN_ONE] = () => loaded.promise;
    await press(GO_ON);
    await pass(1_000);
    expect(text()).toContain(WARNING);
    loaded.resolve(Response.json(requestIn('canBeAdded', checking())));
    await pass();
    expect(document.querySelector('[role=alert]')).not.toBeNull();
    answers[path] = saved;
    if (!button(GO_ON)) {
      // It can have been confirmed, so that question starts again.
      await start();
    }
    expect(text()).toContain(WARNING);
    await press(GO_ON);
    expect(new Set(sentTimes())).toEqual(new Set([AT]));
  });

  it('says it when they arrived meanwhile', async () => {
    answers[path] = problem(409, 'additions-running');
    await open(canAdd());
    await start();
    later({
      ...{ adding: undefined, received: { at: LATER, files: 1, leftOut: [] } },
      rounds: [{ ...ROUND, id: 'round-2', round: 2, leftOut: [], files: [NEW_FILE] }, ROUND],
    });
    await press(last);
    expect(text()).not.toContain(WARNING);
    expect(text()).toContain(gone);
    expect(text()).not.toContain(last === 'Send' ? 'New files have' : last);
  });

  it('says it when they came back meanwhile', async () => {
    answers[path] = problem(409, 'additions-running');
    await open(canAdd());
    await start();
    await press(last);
    expect(text()).not.toContain(WARNING);
    expect(text()).toContain(back);
    expect(button(last)).toBeDefined();
  });
});

describe('beside the Map', () => {
  it.each<[string, object, object]>([
    ['was sent', canAdd(), checking()],
    ['came back', checking(), canAdd()],
    ['arrived', checking(), { adding: undefined, rounds: [{ ...ROUND, round: 2 }, ROUND] }],
  ])('it shows that something %s', async (_, before, after) => {
    window.history.replaceState(null, '', '/map/one');
    const row = (more: object, newestRound: number) =>
      rowOf(requestIn('canBeAdded', more), { newestRound });
    answers[ON_MAP] = map('m1', row(before, 1));
    answers['GET practices/' + PRACTICE + '/requests/open/mark'] = json({
      ...{ mark: 'm1', askAgainSeconds: 15 },
    });
    await open(before);
    await pass(40_000);
    const count = loads();
    expect(count).toBeGreaterThan(0);
    later(after);
    answers[ON_MAP] = map('m2', row(after, 'rounds' in after ? 2 : 1));
    answers['GET practices/' + PRACTICE + '/requests/open/mark'] = json({
      ...{ mark: 'm2', askAgainSeconds: 15 },
    });
    await pass(40_000);
    expect(loads()).toBe(count + 1);
  });
});
