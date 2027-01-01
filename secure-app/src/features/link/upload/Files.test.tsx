import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from '../../../App';
import '../../../i18n';

const LINK = '0190c1a0-0000-7000-8000-000000000001';
const MB = 1024 * 1024;
const PART = 4;
const RED_GUM = { name: 'Red Gum Clinic', phone: '(02) 5550 1234' };
const SENT = "Your files were sent, and we're checking them. You can close this page.";
const problem = (status: number, code: string, more = {}) =>
  Response.json({ type: 'about:blank', status, code, ...more }, { status });
const nothing = () => new Response(null, { status: 204 });

interface Known {
  id: string;
  name: string;
  size: number;
  modified: number;
  partSize: number;
  state: 'UPLOADING' | 'CHECKING' | 'PASSED';
  begun: number[];
  late: boolean;
}
// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let files: Known[];
let refused: {
  id: string;
  name: string;
  size: number;
  why: string;
  inner: string | null;
  leftOut: boolean;
  /** The file that was added in its place. */
  by?: string;
}[];
let sent: { at: string; name: string; kind: string } | undefined;
let isOpen: boolean;
let returned: string | undefined;
let keptUntil: string | undefined;
let limits: {
  size: number;
  files: number;
  endings: string[];
  partSize: number;
  unsentHours: number;
};
/** What the test says instead, by the end of the address. */
let instead: Partial<Record<string, (body: never) => Response | Promise<Response>>>;
let asked: { what: string; body: unknown }[];
/** The parts that reached the store, as "<file> <number>". */
let stored: string[];
/** What the store says, and nothing while the connection is away. */
let store: () => number | undefined | 'waits';
let calls: Call[];

/** In place of the one of the browser, which jsdom can't send anywhere. */
class Call {
  status = 0;
  headers: Record<string, string> = {};
  upload: { onprogress?: (event: { loaded: number }) => void } = {};
  onloadend?: () => void;
  address = '';
  open(_: string, address: string) {
    this.address = address;
  }
  setRequestHeader(name: string, value: string) {
    this.headers[name] = value;
  }
  abort() {
    this.status = 0;
    this.onloadend?.();
  }
  end(status: number) {
    this.status = status;
    if (status === 200) {
      stored.push(this.address.replace('https://store.example/', '').replace('/', ' '));
    }
    this.onloadend?.();
  }
  send(part: Blob) {
    calls.push(this);
    expect(part.type).toBe('');
    // 32 bytes, as the store expects them.
    expect(this.headers).toEqual({
      'x-amz-checksum-sha256': expect.stringMatching(/^[\w+/]{43}=$/) as unknown,
    });
    this.upload.onprogress?.({ loaded: Math.floor(part.size / 2) });
    const status = store();
    if (status !== 'waits') {
      queueMicrotask(() => {
        this.end(status ?? 0);
      });
    }
  }
}

/** As the server: one is hidden while the file in its place is uploaded, and gone when that arrives. */
function list() {
  const inPlace = ({ by }: { by?: string }) => files.find((one) => one.id === by)?.state;
  refused = refused.filter((one) => !['CHECKING', 'PASSED'].includes(inPlace(one) ?? ''));
  return Response.json({
    ...{ open: isOpen, files, limits, ...(sent && { sent }), ...(returned && { returned }) },
    ...(!sent && files.length > 0 && keptUntil && { keptUntil }),
    ...(sent && refused.some((one) => !one.leftOut) && { answerBy: '2026-12-27T03:30:00Z' }),
    refused: refused.filter((one) => inPlace(one) !== 'UPLOADING'),
  });
}

/** What was sent is a draft again. */
function giveBack(why: string) {
  sent = undefined;
  isOpen = true;
  returned = why;
}

function answer(what: string, body: Record<string, unknown>): Response {
  const [, refusedId] = /^files\/([\w-]{36})\/leave-out$/.exec(what) ?? [];
  const [, id = '', call = refusedId ? 'leave' : what] =
    /^files\/([\w-]{36})\/(\w+)$/.exec(what) ?? [];
  const file = files.find((one) => one.id === id);
  if (id && !file) {
    return problem(404, 'not-found');
  }
  switch (call) {
    case 'request':
      return Response.json({
        ...{ reference: '7KQ-4TX', urgent: false, practice: RED_GUM, usbRefused: false },
        ...{ patient: { name: 'Zoë Nguyễn', dateOfBirth: '1961-04-03', phone: '0491 570 006' } },
        ...{
          formState: 'READY',
          form: { oldPractice: 'Possum Rooms', lines: [], printable: true },
        },
        ...{ answers: sent ? [] : ['PHONE_FIRST'], uploads: true },
      });
    case 'files':
      return list();
    case 'files/add': {
      const { name, size, modified } = body as { name: string; size: number; modified: number };
      const added = crypto.randomUUID();
      refused.filter((one) => one.id === body.replaces).forEach((one) => (one.by = added));
      refused.forEach((one) => (one.leftOut = false));
      files.push({
        ...{ id: added, name, size, modified, partSize: PART },
        ...{ state: 'UPLOADING', begun: [], late: false },
      });
      return Response.json({ file: added });
    }
    case 'continue':
      refused.filter((one) => one.id === body.replaces).forEach((one) => (one.by = id));
      return Response.json({
        whole: false,
        arrived: stored.filter((one) => one.startsWith(id)).map((one) => Number(one.slice(37))),
      });
    case 'part':
      return Response.json({ address: `https://store.example/${id}/${String(body.number)}` });
    case 'finish': {
      const missing = Array.from({ length: Math.ceil((file?.size ?? 0) / PART) }, (_, i) => i + 1)
        // Every file of these tests begins with nothing in the store.
        .filter((number) => !stored.includes(`${id} ${String(number)}`));
      if (missing.length > 0) {
        return problem(409, 'parts-missing', { parts: missing });
      }
      if (file) {
        file.state = 'CHECKING';
      }
      return nothing();
    }
    case 'remove':
      files = files.filter((one) => one.id !== id);
      return nothing();
    case 'leave':
      refused.filter((one) => one.id === refusedId).forEach((one) => (one.leftOut = true));
      return list();
    case 'files/take-back':
      giveBack('REPLACING');
      return list();
    case 'send':
      returned = undefined;
      sent = { at: '2026-12-24T01:00:00Z', name: String(body.name), kind: String(body.kind) };
      isOpen = false;
      return list();
    default:
      throw new Error(`Not expected: ${what}`);
  }
}

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
/** Checksums are calculated outside the clock of the test. */
async function settle(until: () => boolean) {
  for (let i = 0; !until(); i++) {
    if (i > 200) {
      throw new Error(`It didn't get there: ${document.body.textContent}`);
    }
    await act(async () => {
      await new Promise((next) => setImmediate(next));
    });
    await pass(0);
  }
}
const text = () => document.body.textContent;
const says = (words: string) => settle(() => text().includes(words));
const bodies = (what: string) =>
  asked.filter((one) => one.what.endsWith(what)).map((one) => one.body as Record<string, unknown>);
const file = (name: string, content = 'invented', modified = 1000) =>
  new File([content], name, { lastModified: modified, type: 'application/pdf' });
const choose = (...chosen: File[]) => {
  act(() => {
    const input = document.querySelector('input[type=file]');
    fireEvent.change(input ?? document, { target: { files: chosen } });
  });
};
const button = (name: string) => screen.getByRole('button', { name });
async function press(name: string) {
  fireEvent.click(button(name));
  await pass(0);
}
/** Whether the browser lets somebody go without a question. */
const isLeaving = () => window.dispatchEvent(new Event('beforeunload', { cancelable: true }));
/** As a browser does it, so that no page of before asks something when the next one is left. */
function leave() {
  fireEvent(window, new Event('pagehide'));
  cleanup();
}
async function open() {
  window.history.replaceState(null, '', '/upload#invented-token_1');
  render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
  await settle(() => !text().includes('Please wait a moment') && !text().includes('Looking for'));
}
function fillIn(name: string, kind: string) {
  fireEvent.change(screen.getByRole('textbox', { name: 'Your name' }), { target: { value: name } });
  fireEvent.click(screen.getByRole('radio', { name: new RegExp(`^${kind}`) }));
}

beforeEach(() => {
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date', 'performance'],
  });
  vi.stubGlobal('XMLHttpRequest', Call);
  files = [];
  refused = [];
  sent = undefined;
  isOpen = true;
  returned = undefined;
  keptUntil = undefined;
  limits = {
    ...{ size: 20, files: 3, endings: ['pdf', 'jpg', 'zip'], partSize: PART },
    unsentHours: 24,
  };
  instead = {};
  asked = [];
  stored = [];
  calls = [];
  store = () => 200;
  server.mockImplementation(async (request) => {
    const what = request.url.replace(/^.*\/api\/visitor\/(links\/[\w-]{36}\/)?/, '');
    const body = (await request.text()) || '{}';
    asked.push({ what, body: JSON.parse(body) });
    const other = instead[what.replace(/^files\/[\w-]{36}\//, '')];
    if (other) {
      return other(JSON.parse(body) as never);
    }
    switch (what) {
      case 'links/open':
        return Response.json({
          ...{ link: LINK, state: 'WORKS', practice: RED_GUM, codesSent: 1, codeSent: false },
          ...{ codeOpen: false, rememberDays: 30 },
          visit: { secondsLeft: 3600, secondsUntilWarning: 3540 },
        });
      case 'active':
      case `links/${LINK}`:
        return Response.json({ secondsLeft: 3600, secondsUntilWarning: 3540 });
      default:
        return answer(what, JSON.parse(body) as Record<string, unknown>);
    }
  });
});

afterEach(() => {
  leave();
  server.mockReset();
  vi.useRealTimers();
});

describe('the files of an old practice', () => {
  it('go to the store in parts, and are sent once', async () => {
    await open();
    expect(text()).toContain('Drop the records here');
    expect(text()).toContain(
      'You can add PDF, JPG or ZIP files, 3 at most and up to 1 KB together.',
    );
    expect(text()).not.toContain('please phone Red Gum Clinic on (02) 5550 1234. Until');
    choose(file('letters.pdf', 'invented'), file('SCAN.JPG', 'abc'));
    await says('2 of 2 files have arrived.');
    expect(stored).toHaveLength(3);
    const [first] = bodies('files/add');
    expect(first).toMatchObject({ name: 'letters.pdf', size: 8, modified: 1000 });
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    expect(bodies('send')).toEqual([
      {
        press: expect.stringMatching(/^[\da-f-]{36}$/) as unknown,
        files: files.map(({ id }) => id),
        name: 'Priya Invented',
        kind: 'FULL',
      },
    ]);
    expect(text()).toContain('Priya Invented');
    expect(text()).toContain('letters.pdf');
    // Nothing that isn't true yet, and nothing left to press.
    expect(text()).not.toMatch(/virus|download the|No USB/);
    expect(screen.queryByRole('button', { name: "I can't send this" })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();
  });

  it('say what a summary means, without stopping anybody', async () => {
    await open();
    choose(file('main.pdf'));
    await says('1 of 1 file has arrived.');
    const words = "Red Gum Clinic asked for the full record. We'll tell them this is a summary.";
    expect(text()).not.toContain(words);
    fillIn('Priya Invented', 'Summary');
    expect(text()).toContain(words);
    expect(text()).toContain('Everything you hold: notes, results and letters');
    expect(text()).toContain('Main points only: conditions, medicines and allergies');
    await press('Send records');
    await says(SENT);
    expect(bodies('send')[0]?.kind).toBe('SUMMARY');
  });

  it('that are not accepted are named with the reason, and the others go on', async () => {
    limits.size = 12;
    await open();
    choose(
      ...[file('record.docx'), file('photo.HEIC'), file('empty.pdf', ''), file('trick.pdf.exe')],
      ...[file('.pdf'), file('good.pdf', 'fine'), file('large.pdf', 'much too large')],
    );
    await says('1 of 1 file has arrived.');
    for (const words of [
      "record.docx wasn't added. Files of this kind aren't accepted.",
      "photo.HEIC wasn't added. Photos of this kind aren't accepted. Send it as a JPG instead.",
      "empty.pdf wasn't added, because it's empty.",
      "trick.pdf.exe wasn't added. Files of this kind aren't accepted.",
      ".pdf wasn't added. Files of this kind aren't accepted.",
      "large.pdf wasn't added. All files together can have 1 KB at most.",
    ]) {
      expect(text()).toContain(words);
    }
    expect(bodies('files/add').map(({ name }) => name)).toEqual(['good.pdf']);
  });

  it('are all known to the server, in their order, before the first one is sent', async () => {
    let next: (() => void) | undefined;
    instead['files/add'] = (body: Record<string, unknown>) =>
      new Promise((resolve) => {
        next = () => {
          next = undefined;
          resolve(answer('files/add', body));
        };
      });
    await open();
    choose(file('1.pdf', 'a'), file('2.pdf', 'b'), file('3.pdf', 'c'));
    for (const name of ['1.pdf', '2.pdf', '3.pdf']) {
      await settle(() => next !== undefined);
      expect(bodies('files/add').at(-1)?.name).toBe(name);
      expect(bodies('part')).toHaveLength(0);
      next?.();
    }
    await says('3 of 3 files have arrived.');
    expect(files.map(({ name }) => name)).toEqual(['1.pdf', '2.pdf', '3.pdf']);
  });

  it('are sent two at a time, although there is room for more parts', async () => {
    store = () => 'waits';
    await open();
    choose(file('1.pdf', 'a'), file('2.pdf', 'b'), file('3.pdf', 'c'));
    await settle(() => calls.length === 2);
    await settle(() => true);
    expect(bodies('part')).toHaveLength(2);
    for (let ended = 0; ended < 3; ended++) {
      await settle(() => calls.length > ended);
      act(() => {
        calls[ended]?.end(200);
      });
    }
    await says('3 of 3 files have arrived.');
  });

  it('are sent three parts at a time, of all of them together', async () => {
    limits.size = 100;
    store = () => 'waits';
    await open();
    choose(file('1.pdf', 'aaaabbbbccccddddeeee'), file('2.pdf', 'a'), file('3.pdf', 'b'));
    await settle(() => calls.length === 3);
    await settle(() => true);
    expect(calls).toHaveLength(3);
    expect(bodies('part')).toHaveLength(3);
    const isEnded = (at: number) => {
      act(() => {
        calls[at]?.end(200);
      });
    };
    for (let ended = 0; ended < 4; ended++) {
      isEnded(ended);
      await settle(() => calls.length === ended + 4 || calls.length === 6);
      await settle(() => true);
      expect(calls.length).toBeLessThanOrEqual(ended + 4);
    }
    // The third file waits for one of the first two.
    const third = files[2]?.id ?? '';
    expect(calls.slice(0, 6).filter(({ address }) => address.includes(third))).toHaveLength(0);
    for (let at = 4; at < 7; at++) {
      await settle(() => calls.length > at);
      isEnded(at);
    }
    await says('3 of 3 files have arrived.');
  });

  it('are counted, and one that is there is not added twice', async () => {
    await open();
    choose(file('1.pdf', 'a'), file('2.pdf', 'b'), file('3.pdf', 'c'), file('4.pdf', 'd'));
    await says('3 of 3 files have arrived.');
    expect(text()).toContain("4.pdf wasn't added. You can add 3 files at most.");
    choose(file('1.pdf', 'a'));
    expect(text()).toContain('1.pdf is already on the page.');
    expect(bodies('files/add')).toHaveLength(3);
  });

  it('can be refused by the server, too', async () => {
    const nextAt = new Date(2026, 11, 24, 14, 35).toISOString();
    vi.setSystemTime(new Date(2026, 11, 24, 9));
    instead['files/add'] = ({ name }: { name: string }) =>
      name === 'long.pdf'
        ? problem(422, 'file-refused', { why: 'NAME' })
        : problem(429, 'upload-limit', { nextAt });
    await open();
    choose(file('long.pdf'), file('more.pdf'));
    await says('because its name is too long');
    await says('more.pdf wasn');
    expect(text()).toMatch(
      /You can add it at 2:35\spm\. The files that have arrived can still be sent/,
    );
    expect(screen.queryAllByRole('listitem').length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();
  });

  it('dropped on the page count, and a folder says what to do', async () => {
    await open();
    const item = (name: string, isDirectory: boolean) => ({
      webkitGetAsEntry: () => ({ isDirectory }),
      getAsFile: () => file(name),
    });
    const drop = screen.getByText('Drop the records here');
    fireEvent.drop(drop, {
      dataTransfer: { items: [item('scans', true), item('letters.pdf', false)] },
    });
    await says('1 of 1 file has arrived.');
    expect(text()).toContain(
      "scans wasn't added, because it's a folder. Add the files in it, or make a ZIP.",
    );
    // Beside it, the browser would leave the page and open the file.
    expect(fireEvent.drop(document.body)).toBe(false);
    expect(fireEvent.dragOver(document.body)).toBe(false);
  });
});

describe('an upload that is interrupted', () => {
  it('goes on by itself after the last part that arrived', async () => {
    let isAway = false;
    store = () => (isAway || stored.length === 1 ? undefined : 200);
    instead.part = (body: { number: number }) => {
      if (stored.length === 1) {
        isAway = true;
      }
      return isAway
        ? Promise.reject(new TypeError('failed'))
        : answer(asked.at(-1)?.what ?? '', body);
    };
    await open();
    choose(file('long.pdf', '12345678abcd'));
    await settle(() => stored.length === 1 && text().includes('Waiting for the connection'));
    expect(text()).toContain("Waiting for the connection. We'll go on by ourselves.");
    const before = [...stored];
    isAway = false;
    delete instead.part;
    store = () => 200;
    act(() => {
      window.dispatchEvent(new Event('online'));
    });
    await pass(31_000);
    await says('1 of 1 file has arrived.');
    expect(text()).not.toContain('Waiting for the connection');
    // No part that had arrived was sent again.
    expect(new Set(stored).size).toBe(stored.length);
    expect(stored).toContain(before[0]);
    expect(bodies('files/add')).toHaveLength(1);
  });

  it('stops after three tries that the store refused, and can be tried again', async () => {
    store = () => 403;
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    await pass(1000);
    await settle(() => calls.length === 2);
    await pass(2000);
    await says("This file couldn't be uploaded. Please try again.");
    expect(calls).toHaveLength(3);
    // Each time with a new address.
    expect(bodies('part')).toHaveLength(3);
    store = () => 200;
    await press('Try again with letters.pdf');
    await says('1 of 1 file has arrived.');
    expect(bodies('files/add')).toHaveLength(1);
  });

  it('is not believed before the store has every part', async () => {
    // A filter of a network can answer in place of the store.
    let lies = 1;
    const end = vi.spyOn(Call.prototype, 'end').mockImplementation(function (this: Call, status) {
      this.status = status;
      if (lies-- <= 0) {
        stored.push(this.address.replace('https://store.example/', '').replace('/', ' '));
      }
      this.onloadend?.();
    });
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    expect(calls).toHaveLength(2);
    expect(bodies('finish')).toHaveLength(2);
    end.mockRestore();
  });

  it('goes on when somebody comes back and chooses the same file', async () => {
    const id = crypto.randomUUID();
    files = [
      {
        ...{ id, name: 'long.pdf', size: 12, modified: 1000, partSize: PART },
        ...{ state: 'UPLOADING', begun: [1, 2], late: false },
      },
    ];
    stored = [`${id} 1`];
    await open();
    expect(text()).toContain(
      "This file hasn't arrived whole. To go on, choose the same file again.",
    );
    choose(file('long.pdf', '12345678abcd'));
    await says('1 of 1 file has arrived.');
    const parts = bodies('continue')[0]?.parts as { number: number; checksum: string }[];
    expect(parts.map(({ number }) => number)).toEqual([1, 2]);
    expect(parts[0]?.checksum).toMatch(/^[\da-f]{64}$/);
    expect(stored.sort()).toEqual([`${id} 1`, `${id} 2`, `${id} 3`]);
    expect(new Set(bodies('part').map(({ number }) => number))).toEqual(new Set([2, 3]));
    expect(bodies('part')).toHaveLength(2);
    expect(bodies('files/add')).toHaveLength(0);
  });

  it('starts again with another file of the same name', async () => {
    const id = crypto.randomUUID();
    files = [
      {
        ...{ id, name: 'long.pdf', size: 3, modified: 1000, partSize: PART },
        ...{ state: 'UPLOADING', begun: [1], late: false },
      },
    ];
    instead.continue = () => problem(409, 'file-changed');
    await open();
    choose(file('long.pdf', 'xyz'));
    await says('1 of 1 file has arrived.');
    expect(asked.some(({ what }) => what === `files/${id}/remove`)).toBe(true);
    expect(files).toHaveLength(1);
    expect(files[0]?.id).not.toBe(id);
  });

  /** A file that somebody began before. */
  const begun = (name: string, more: Partial<Known> = {}): Known => ({
    ...{ id: crypto.randomUUID(), name, size: 3, modified: 1000, partSize: PART },
    ...{ state: 'UPLOADING', begun: [1], late: false, ...more },
  });
  const removals = () => asked.filter(({ what }) => what.endsWith('/remove'));

  it.each([
    ['two spaces', 'Results  of May.pdf', 'Results of May.pdf'],
    ['spaces that never break', 'Results\u00a0of\u202fMay.pdf', 'Results of May.pdf'],
    ['something that nobody sees', 'Re\u200bsults\u00ad of May.pdf', 'Results of May.pdf'],
  ])('goes on although the server keeps the name without %s', async (_, name, kept) => {
    const before = begun(kept);
    files = [before];
    await open();
    choose(file(name, 'xyz'));
    await says('1 of 1 file has arrived.');
    expect(bodies('files/add')).toHaveLength(0);
    expect(bodies('continue')).toHaveLength(1);
    // Now it is there, under whichever name it is chosen.
    leave();
    await open();
    choose(file(name, 'xyz'));
    await says('is already on the page.');
    expect(files).toEqual([before]);
  });

  it('goes on when only the signs in the name differ, and the content is the same', async () => {
    const before = begun('Results 1.pdf');
    files = [before];
    await open();
    choose(file('Results-1.pdf', 'xyz'));
    await says('1 of 1 file has arrived.');
    expect(files).toEqual([before]);
    expect(bodies('files/add')).toHaveLength(0);
  });

  it.each([
    ['Results-1.pdf', 'Results 1.pdf'],
    ['Results  1.pdf', 'Results 1.pdf'],
  ])('leaves another file alone whose name is nearly the same (%s)', async (name, kept) => {
    const before = begun(kept);
    files = [before];
    instead.continue = () => problem(409, 'file-changed');
    await open();
    choose(file(name, 'xyz'));
    await says('1 of 2 files have arrived.');
    expect(removals()).toHaveLength(0);
    expect(files).toHaveLength(2);
    expect(files[0]).toBe(before);
    expect(before.state).toBe('UPLOADING');
    expect(bodies('files/add')[0]).toMatchObject({ name });
  });

  it.each([
    ['CHECKING' as const, []],
    ['UPLOADING' as const, []],
  ])('adds a file beside one like it that can not be compared (%s)', async (state, parts) => {
    files = [begun('Results 1.pdf', { state, begun: parts })];
    await open();
    choose(file('Results-1.pdf', 'xyz'));
    await settle(() => files.length === 2 && files[1]?.state === 'CHECKING');
    expect(bodies('continue')).toHaveLength(0);
    expect(removals()).toHaveLength(0);
  });

  it('sends a part again that nobody compared, and removes nothing when it is another one', async () => {
    const before = begun('long.pdf', { size: 8 });
    files = [before];
    // A colleague is sending it at this moment. The second part of theirs isn't the one of this file.
    instead.part = ({ number }: { number: number }) =>
      asked.at(-1)?.what === `files/${before.id}/part` && number === 2
        ? problem(409, 'file-changed')
        : answer(asked.at(-1)?.what ?? '', { number });
    await open();
    choose(file('long.pdf', '12345678'));
    await says('1 of 2 files have arrived.');
    expect(removals()).toHaveLength(0);
    expect(files.map(({ id }) => id)).toContain(before.id);
    expect(bodies('files/add')).toHaveLength(1);
  });

  it('says that a file is there already when a colleague was faster', async () => {
    const before = begun('letters.pdf');
    files = [before];
    instead.continue = () => {
      before.state = 'CHECKING';
      return Response.json({ whole: true, arrived: [] });
    };
    await open();
    choose(file('letters.pdf', 'xyz'));
    await says('letters.pdf is already on the page.');
    await says('1 of 1 file has arrived.');
    expect(calls).toHaveLength(0);
    // The same between two of its parts.
    before.state = 'UPLOADING';
    delete instead.continue;
    instead.part = () => {
      before.state = 'CHECKING';
      return problem(409, 'files-closed');
    };
    leave();
    await open();
    choose(file('letters.pdf', 'xyz'));
    await says('letters.pdf is already on the page.');
    expect(files).toHaveLength(1);
  });

  it('says so when the file can not be read any more', async () => {
    await open();
    const gone = file('letters.pdf');
    gone.slice = () => ({ size: 4, arrayBuffer: () => Promise.reject(new Error('gone')) }) as Blob;
    choose(gone);
    await says('This file was changed or moved');
    expect(calls).toHaveLength(0);
    // The same one again takes its place.
    choose(file('letters.pdf'));
    await says('1 of 1 file has arrived.');
  });

  it('counts as somebody who is there', async () => {
    await open();
    await pass(16_000);
    expect(bodies('active')).toHaveLength(0);
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    expect(bodies('active')).toHaveLength(1);
  });

  it('asks before the page is left, and only then', async () => {
    store = () => 'waits';
    await open();
    expect(isLeaving()).toBe(true);
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    expect(text()).toContain('Uploading: 33%');
    expect(screen.getByRole('progressbar', { name: 'Uploading letters.pdf' })).toBeTruthy();
    expect(isLeaving()).toBe(false);
    act(() => {
      calls[0]?.end(200);
    });
    await says('1 of 1 file has arrived.');
    // It has arrived, and nobody gets it before "Send records".
    expect(text()).toContain(
      'Nothing is sent until you press "Send records". Files that aren\'t sent are deleted 24 hours after they were added.',
    );
    expect(isLeaving()).toBe(false);
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    expect(text()).not.toContain('Nothing is sent until');
    expect(isLeaving()).toBe(true);
  });

  it('says for one hour, too, how long files are kept', async () => {
    limits.unsentHours = 1;
    await open();
    expect(text()).not.toContain('Nothing is sent until');
    choose(file('letters.pdf', 'abc'));
    await says('deleted 1 hour after they were added.');
  });

  /** So many minutes, of which only the last one is lived through. */
  async function later(minutes: number) {
    vi.setSystemTime(Date.now() + (minutes - 1) * 60_000);
    await pass(60_000);
    await settle(() => true);
  }
  const failed = () => Promise.resolve(new Response('', { status: 500 }));

  it.each(['files/add', 'part', 'finish'])(
    'ends after three answers of %s that nobody understands, and others go on',
    async (what) => {
      let calls = 0;
      instead[what] = () => {
        calls++;
        return failed();
      };
      await open();
      choose(file('letters.pdf', 'abc'));
      await settle(() => calls === 1);
      expect(text()).not.toContain('Waiting for the connection');
      await pass(1000);
      await settle(() => calls === 2);
      await pass(2000);
      await says("This file couldn't be uploaded. Please try again.");
      expect(calls).toBe(3);
      expect(isLeaving()).toBe(true);
      instead = {};
      choose(file('other.pdf', 'abc'));
      await says('1 of 2 files have arrived.');
      await press('Try again with letters.pdf');
      await says('2 of 2 files have arrived.');
      expect(files).toHaveLength(2);
    },
  );

  it.each([502, 503, 504])(
    'waits for a store that is away, but not for ever (%i)',
    async (status) => {
      instead.part = () => new Response('', { status });
      await open();
      choose(file('letters.pdf', 'abc'));
      await says('Waiting for the connection');
      await later(9);
      expect(text()).toContain('Waiting for the connection');
      await later(2);
      await says("This file couldn't be uploaded. Please try again.");
      expect(text()).not.toContain('Waiting for the connection');
    },
  );

  it('waits as long as it takes for the connection, and as long as the server says', async () => {
    let answer = (): Promise<Response> => Promise.reject(new TypeError('failed'));
    instead.part = () => answer();
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('Waiting for the connection');
    await later(30);
    expect(text()).toContain('Waiting for the connection');
    answer = () =>
      Promise.resolve(
        Response.json(
          { code: 'too-many-calls' },
          { status: 429, headers: { 'Retry-After': '100' } },
        ),
      );
    await pass(31_000);
    await settle(() => true);
    const before = bodies('part').length;
    delete instead.part;
    await pass(45_000);
    await settle(() => true);
    expect(bodies('part')).toHaveLength(before);
    await pass(56_000);
    await says('1 of 1 file has arrived.');
  });

  it('gives up a call that says nothing for a minute', async () => {
    store = () => 'waits';
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    store = () => 200;
    await pass(61_000);
    await settle(() => calls.length === 2);
    await says('1 of 1 file has arrived.');
  });
});

describe('a file', () => {
  it('can be removed, and the keyboard goes on at the next one', async () => {
    await open();
    choose(file('1.pdf', 'a'), file('2.pdf', 'b'));
    await says('2 of 2 files have arrived.');
    await press('Remove 1.pdf');
    expect(document.activeElement).toBe(button('Remove 2.pdf'));
    await says('1 of 1 file has arrived.');
    await press('Remove 2.pdf');
    await says('Drop the records here');
    expect(document.activeElement).toBe(button('Choose files'));
    expect(files).toEqual([]);
  });

  it('can be removed while it is on its way', async () => {
    store = () => 'waits';
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    const end = vi.spyOn(calls[0] ?? new Call(), 'abort');
    await press('Remove letters.pdf');
    await says('Drop the records here');
    expect(end).toHaveBeenCalled();
    expect(bodies('finish')).toHaveLength(0);
  });

  it.each(['lost', 'open'])('is taken back while its answer is %s', async (how) => {
    let isAway = true;
    instead['files/add'] = (body: Record<string, unknown>) => {
      if (!isAway) {
        return answer('files/add', body);
      }
      // The server heard it.
      if (files.length === 0) {
        answer('files/add', body);
      }
      return how === 'lost'
        ? Promise.reject(new TypeError('failed'))
        : new Promise(() => undefined);
    };
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => bodies('files/add').length === 1);
    const [there] = files;
    instead['files/add'] = () => Response.json({ file: there?.id });
    isAway = false;
    await press('Remove letters.pdf');
    await settle(() => files.length === 0);
    await says('Drop the records here');
    const [first, second] = bodies('files/add');
    expect(second).toEqual(first);
    expect(asked.some(({ what }) => what === `files/${there?.id ?? ''}/remove`)).toBe(true);
    expect(calls).toHaveLength(0);
  });

  it.each([
    ['file-stuck', "This file couldn't be uploaded, although we tried many times."],
    ['file-changed', 'This file was changed or moved'],
  ])('says what the server says about a part (%s)', async (code, words) => {
    instead.part = () => problem(409, code);
    await open();
    choose(file('letters.pdf', 'abc'));
    await says(words);
    // Trying the same again can't help.
    expect(screen.queryByRole('button', { name: /^Try again/ })).toBeNull();
    expect(button('Remove letters.pdf')).toBeTruthy();
    expect(bodies('part')).toHaveLength(1);
  });

  it('that somebody else removed is named', async () => {
    await open();
    instead.part = () => problem(404, 'not-found');
    choose(file('letters.pdf', 'abc'));
    files = [];
    await says("letters.pdf isn't here any more. Somebody removed it, or its time was over.");
  });

  it('that could not be removed stays', async () => {
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    instead.remove = () => Promise.reject(new TypeError('failed'));
    await press('Remove letters.pdf');
    await says("We don't know whether letters.pdf was removed. Please try again.");
    expect(button('Remove letters.pdf')).toBeTruthy();
  });
});

describe('"Send records"', () => {
  it('says until when unsent files are kept, also when that is sooner than usual', async () => {
    vi.setSystemTime(new Date('2026-12-24T01:00:00Z'));
    keptUntil = new Date(2026, 11, 25, 14, 34, 30).toISOString();
    await open();
    choose(file('letters.pdf'));
    await says('1 of 1 file has arrived.');
    expect(text()).toContain(
      "Files that aren't sent before 2:35 pm on Friday 25 December are deleted.",
    );
    expect(text()).not.toContain('24 hours');
  });

  it('says when it can be pressed again after too many times within a day', async () => {
    vi.setSystemTime(new Date('2026-12-24T01:00:00Z'));
    await open();
    choose(file('letters.pdf'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    const nextAt = new Date(2026, 11, 25, 14, 34, 30).toISOString();
    instead.send = () => problem(429, 'upload-limit', { nextAt });
    await press('Send records');
    await says(
      "Nothing was sent, because the records were sent too often within a day. You can send them at 2:35 pm on Friday 25 December. If you can't wait, please phone Red Gum Clinic on (02) 5550 1234.",
    );
    delete instead.send;
    await press('Send records');
    await says(SENT);
  });

  it('says what is missing, and sends nothing', async () => {
    await open();
    await press('Send records');
    await says('Add at least one file.');
    expect(text()).toContain('Type your name.');
    expect(text()).toContain('Choose full record or summary.');
    store = () => 'waits';
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    fillIn('   ', 'Full record');
    await press('Send records');
    await says("Wait until every file has arrived, or remove what isn't finished.");
    expect(text()).toContain('Type your name.');
    expect(bodies('send')).toHaveLength(0);
  });

  it('is the same press after a lost answer', async () => {
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    instead.send = () => Promise.reject(new TypeError('failed'));
    await press('Send records');
    await says("We don't know whether the records were sent.");
    delete instead.send;
    await press('Send records');
    await says(SENT);
    const [first, second] = bodies('send');
    expect(second).toEqual(first);
  });

  it('shows the new list when a colleague changed it', async () => {
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    instead.send = () => {
      files.push({
        ...{ id: crypto.randomUUID(), name: 'other.pdf', size: 3, modified: 5, partSize: PART },
        ...{ state: 'CHECKING', begun: [], late: false },
      });
      delete instead.send;
      return problem(409, 'files-changed');
    };
    await press('Send records');
    await says('other.pdf');
    expect(text()).toContain('Nothing was sent, because somebody added or removed a file.');
    await press('Send records');
    await says(SENT);
    expect(bodies('send')[1]?.files).toHaveLength(2);
  });

  it('knows the last file although no list named it yet', async () => {
    await open();
    choose(file('1.pdf', 'a'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    // From now on, no list comes back.
    instead.files = () => new Promise(() => undefined);
    choose(file('2.pdf', 'b'));
    await says('2 of 2 files have arrived.');
    await press('Send records');
    await says(SENT);
    expect(bodies('send')[0]?.files).toEqual(files.map(({ id }) => id));
  });

  it('is another press when the records are sent another time', async () => {
    await open();
    for (const name of ['1.pdf', '2.pdf']) {
      choose(file(name, 'a'));
      await says(name === '1.pdf' ? '1 of 1 file' : '2 of 2 files');
      fillIn('Priya Invented', 'Full record');
      // Whatever opens it again: this page is still there.
      instead.send = () => {
        delete instead.send;
        return list();
      };
      await press('Send records');
      await settle(() => bodies('send').length === (name === '1.pdf' ? 1 : 2));
      await settle(() => screen.queryByRole('button', { name: 'Send records' }) !== null);
    }
    const [first, second] = bodies('send');
    expect(second?.press).not.toBe(first?.press);
  });

  it.each(['waits', 'is refused'])('names what came too late while it %s', async (how) => {
    await open();
    choose(file('there.pdf', 'a'));
    await says('1 of 1 file has arrived.');
    const close = () => {
      sent = { at: '2026-12-24T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
      isOpen = false;
    };
    instead['files/add'] = () => {
      close();
      return how === 'waits' ? new Promise(() => undefined) : problem(409, 'files-closed');
    };
    choose(file('late.pdf', 'b'), file('later.pdf', 'c'));
    await pass(5000);
    await says(SENT);
    await says('late.pdf and later.pdf');
    expect(text()).toContain(
      "Somebody else sent the records before these files were added: late.pdf and later.pdf. They weren't sent.",
    );
    expect(isLeaving()).toBe(true);
  });

  it('shows what somebody else sent', async () => {
    await open();
    choose(file('letters.pdf', 'abc'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    sent = { at: '2026-12-24T01:00:00Z', name: 'Robin Invented', kind: 'SUMMARY' };
    isOpen = false;
    instead.send = () => problem(409, 'files-closed');
    await press('Send records');
    await says(SENT);
    expect(text()).toContain('Robin Invented');
  });
});

/** As the check does it: the file is gone, and its reason is there. */
function refuse(name: string, why: string, inner?: string) {
  const at = files.findIndex((one) => one.name === name);
  const [gone] = files.splice(at, 1);
  if (!gone) {
    throw new Error(`Not there: ${name}`);
  }
  refused.push({
    // The server says "null" for what isn't there.
    ...{ id: gone.id, name, size: gone.size, why, inner: inner ?? null, leftOut: false },
  });
}
const passed = (name: string) => {
  files.filter((one) => one.name === name).forEach((one) => (one.state = 'PASSED'));
};
const news = () => document.querySelector('p.sr-only[aria-live=polite]')?.textContent;
const looks = () => asked.filter(({ what }) => what === 'files').length;
const seen = (state: DocumentVisibilityState) => {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
  act(() => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
};

describe('the check of a file', () => {
  const inFile = (name: string) => {
    const item = screen.getAllByRole('listitem').find((one) => one.textContent.includes(name));
    if (!item) {
      throw new Error(`Not shown: ${name}`);
    }
    return within(item);
  };

  beforeEach(() => {
    const shown = vi.fn(function (this: HTMLDialogElement) {
      this.open = true;
    });
    HTMLDialogElement.prototype.showModal = shown;
    HTMLDialogElement.prototype.close = vi.fn(function (this: HTMLDialogElement) {
      this.open = false;
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('shows each result by itself, and says it once', async () => {
    await open();
    choose(file('good.pdf'), file('bad.zip', 'other'));
    await says('2 of 2 files have arrived.');
    expect(inFile('good.pdf').getByText('Checking the file…')).toBeTruthy();
    passed('good.pdf');
    await pass(5000);
    expect(inFile('good.pdf').getByText('No viruses found')).toBeTruthy();
    expect(news()).toBe('good.pdf: No viruses found.');
    refuse('bad.zip', 'PASSWORD');
    await pass(5000);
    expect(news()).toBe('bad.zip: Not accepted: this ZIP has a password.');
    expect(text()).toContain('1 of 1 file has arrived.');
    const now = looks();
    // Nothing goes on any more, so nobody asks.
    await pass(300_000);
    expect(looks()).toBe(now);
  });

  it.each([
    ['a.zip', 'VIRUS', undefined, 'we found a virus', 'The file was deleted. Ask whoever'],
    ['a.zip', 'PASSWORD', undefined, 'this ZIP has a password', 'Make the ZIP again without'],
    ['a.PDF', 'PASSWORD', undefined, 'this PDF has a password', 'Save it again without a'],
    [
      'a.zip',
      'PASSWORD',
      'in/b.pdf',
      'a file in it has a password',
      'The problem is in "in/b.pdf".',
    ],
    [
      'a.zip',
      'NOT_ACCEPTED',
      undefined,
      "we don't take this",
      'You can send PDF, JPG, ZIP and XML files.',
    ],
    [
      'a.zip',
      'NOT_ACCEPTED',
      'b.exe',
      "we don't take this",
      'Take it out of the ZIP, then add the',
    ],
    ['a.pdf', 'NOT_ACCEPTED', 'b.exe', "we don't take this", '"b.exe", which is attached to it.'],
    ['a.pdf', 'WRONG_KIND', undefined, "isn't what its name says", 'Export or save it again'],
    ['a.pdf', 'DAMAGED', undefined, 'is damaged or not complete', 'Export or save it again'],
    ['a.zip', 'TOO_MUCH', undefined, 'holds too much to check', 'in several smaller ZIPs'],
    ['a.pdf', 'NOT_SCANNABLE', undefined, "we couldn't check this file", 'Save it as a PDF'],
    [
      'a.xml',
      'NOT_ACCEPTED',
      'b.exe',
      "we don't take this",
      'which is part of it. Export it again',
    ],
    ['a.xml', 'PASSWORD', undefined, 'a file in it has a password', 'Export it again without that'],
    ['a.xml', 'NOT_ACCEPTED', undefined, "we don't take this", 'Export it again without attached'],
    ['a.pdf', 'NOT_ACCEPTED', undefined, "we don't take this", 'Save it as a new PDF without it'],
    ['a.pdf', 'TOO_MUCH', undefined, 'holds too much to check', 'Split it into several smaller'],
    ...['__MACOSX/a/._b.pdf', 'a/._b.pdf', '.DS_Store', 'a/b/.DS_Store'].map(
      (inner): [string, string, string, string, string] => [
        ...(['a.zip', 'NOT_ACCEPTED', inner, "we don't take this"] as const),
        'Your Mac added hidden files to this ZIP. Add the files one by one instead, without a ZIP.',
      ],
    ),
    ['a.zip', 'NOT_ACCEPTED', 'a._b/c', "we don't take this", 'The problem is in "a._b/c".'],
  ])(
    'says what is wrong with %s (%s, %s), and what helps',
    async (name, why, inner, title, help) => {
      limits.endings.push('xml');
      await open();
      choose(file(name));
      await says('1 of 1 file has arrived.');
      refuse(name, why, inner);
      await pass(5000);
      const item = inFile(name);
      expect(item.getByText(new RegExp(`^Not accepted: .*${title}`))).toBeTruthy();
      expect(text()).toContain(help);
    },
  );

  it('says when it takes longer than usual, before and after Send, and stops nobody', async () => {
    const words = "The check is taking longer than usual. You don't need to do anything.";
    await open();
    choose(file('good.pdf'));
    await says('1 of 1 file has arrived.');
    expect(text()).not.toContain(words);
    files.forEach((one) => (one.late = true));
    await pass(5000);
    expect(inFile('good.pdf').getByText(words)).toBeTruthy();
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    // Now nobody needs to stay, so the page says once how they would hear of it.
    expect(text()).toContain(`${words} We'll email you if we need you.`);
    files.forEach((one) => (one.late = false));
    passed('good.pdf');
    await pass(5000);
    expect(text()).not.toContain(words);
  });

  it('never says that there is nothing to do while another file is asked about', async () => {
    await open();
    choose(file('slow.pdf'), file('bad.zip', 'bad'));
    await says('2 of 2 files have arrived.');
    files.forEach((one) => (one.late = true));
    refuse('bad.zip', 'PASSWORD');
    await pass(5000);
    expect(inFile('slow.pdf').getByText('The check is taking longer than usual.')).toBeTruthy();
    expect(text()).not.toContain("You don't need to do anything");
    // It was left out, so nothing is asked any more.
    refused.forEach((one) => (one.leftOut = true));
    await pass(8000);
    expect(text()).toContain("You don't need to do anything");
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    expect(text()).toContain("You don't need to do anything");
    refused.forEach((one) => (one.leftOut = false));
    await pass(8000);
    expect(text()).toContain('The check of the other files is taking longer than usual.');
    expect(text()).not.toContain("You don't need to do anything");
  });

  it('is shown once when the answer about its arrival was lost', async () => {
    await open();
    // This one is being checked, so the list is asked for again and again.
    choose(file('good.pdf', 'fine'));
    await says('1 of 1 file has arrived.');
    let isLost = true;
    instead.finish = () => {
      files.forEach((one) => (one.state = 'CHECKING'));
      return isLost ? Promise.reject(new TypeError('lost')) : problem(404, 'not-found');
    };
    choose(file('bad.zip'));
    await settle(() => bodies('finish').length === 2);
    refuse('bad.zip', 'DAMAGED');
    await pass(5000);
    // The answer is still lost, and the list already says what became of the file.
    await says('is damaged or not complete');
    expect(screen.getAllByText('bad.zip')).toHaveLength(1);
    isLost = false;
    await pass(60_000);
    expect(screen.getAllByText('bad.zip')).toHaveLength(1);
    expect(text()).not.toContain("isn't here any more");
  });

  it('is asked for less often while it takes long, and not while nobody sees the page', async () => {
    await open();
    choose(file('good.pdf'));
    await says('1 of 1 file has arrived.');
    const start = looks();
    await pass(5000);
    expect(looks()).toBe(start + 1);
    await pass(7000);
    expect(looks()).toBe(start + 1);
    await pass(600_000);
    const later = looks();
    const active = bodies('active').length;
    await pass(300_000);
    expect(looks()).toBe(later + 10);
    // That is no sign of somebody who is there.
    expect(bodies('active')).toHaveLength(active);
    seen('hidden');
    await pass(600_000);
    expect(looks()).toBe(later + 10);
    seen('visible');
    await pass(0);
    expect(looks()).toBe(later + 11);
  });

  it('goes on after the records were sent, and shows what becomes of them', async () => {
    await open();
    choose(file('good.pdf'), file('bad.zip', 'other'));
    await says('2 of 2 files have arrived.');
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    expect(inFile('good.pdf').getByText('Checking the file…')).toBeTruthy();
    passed('good.pdf');
    refuse('bad.zip', 'VIRUS');
    await pass(5000);
    expect(inFile('good.pdf').getByText('No viruses found')).toBeTruthy();
    expect(inFile('bad.zip').getByText('Not accepted: we found a virus')).toBeTruthy();
    expect(news()).toBe('good.pdf: No viruses found. bad.zip: Not accepted: we found a virus.');
    expect(screen.queryByRole('button', { name: /Choose another|Continue without/ })).toBeNull();
    expect(text()).toContain("We couldn't accept 1 of your files. Send the others, or replace it.");
    // Nobody can close the page yet.
    expect(text()).not.toContain(SENT);
    // Sent by this page, so nothing came too late.
    expect(text()).not.toContain('Somebody else sent');
  });

  it('keeps the keyboard at a file that is refused', async () => {
    await open();
    choose(file('bad.zip'), file('good.pdf', 'fine'));
    await says('2 of 2 files have arrived.');
    button('Remove bad.zip').focus();
    refuse('bad.zip', 'DAMAGED');
    await pass(5000);
    expect(document.activeElement?.textContent).toContain('bad.zip');
    expect(document.activeElement?.tagName).toBe('LI');
  });
});

describe('a refused file', () => {
  beforeEach(() => {
    HTMLDialogElement.prototype.showModal = function () {
      this.open = true;
    };
    HTMLDialogElement.prototype.close = function () {
      this.open = false;
    };
  });

  async function withRefused(...names: string[]) {
    await open();
    choose(...names.map((name) => file(name)), file('good.pdf', 'fine'));
    await says(`${String(names.length + 1)} of ${String(names.length + 1)} files have arrived.`);
    names.forEach((name) => {
      refuse(name, name.endsWith('.zip') ? 'PASSWORD' : 'DAMAGED');
    });
    await pass(5000);
    fillIn('Priya Invented', 'Full record');
  }

  it('stops Send until it is left out, and the keyboard goes on beside Send', async () => {
    await withRefused('bad.zip');
    await press('Send records');
    expect(text()).toContain('Replace the refused file, or choose "Continue without it".');
    expect(bodies('send')).toEqual([]);
    await press('Continue without it: bad.zip');
    const dialog = within(screen.getByRole('dialog', { name: 'The record will be incomplete' }));
    expect(
      dialog.getByText(
        "bad.zip won't be sent. We'll tell Red Gum Clinic that a file was left out, and it may ask you for it later.",
      ),
    ).toBeTruthy();
    fireEvent.click(dialog.getByRole('button', { name: 'Leave it out' }));
    await pass(0);
    expect(screen.queryByRole('dialog')).toBeNull();
    const words =
      "This record is incompletebad.zip was left out. We'll tell Red Gum Clinic. To include it, add the file again without a password.";
    expect(document.activeElement?.textContent).toBe(words);
    expect(text()).not.toContain('Replace the refused file');
    await press('Send records');
    await says(SENT);
    expect(bodies('send')[0]?.files).toEqual(files.map(({ id }) => id));
    expect(text()).toContain(
      "This record is incompletebad.zip was left out. Not accepted: this ZIP has a password. We'll tell Red Gum Clinic.",
    );
    // Once, and not also among those that were sent.
    expect(
      screen.getAllByRole('listitem').filter((one) => one.textContent.includes('bad')),
    ).toEqual([]);
  });

  it('is asked about again when somebody goes back, or adds another file', async () => {
    await withRefused('bad.pdf');
    await press('Continue without it: bad.pdf');
    fireEvent(screen.getByRole('dialog'), new Event('cancel', { cancelable: true }));
    await pass(0);
    expect(screen.queryByRole('dialog')).toBeNull();
    await press('Continue without it: bad.pdf');
    await press('Go back');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(bodies('leave-out')).toEqual([]);
    await press('Continue without it: bad.pdf');
    await press('Leave it out');
    expect(text()).toContain('To include it, add a copy that we can accept.');
    choose(file('more.pdf', 'more'));
    await says('2 of 2 files have arrived.');
    expect(text()).not.toContain('This record is incomplete');
    expect(button('Continue without it: bad.pdf')).toBeTruthy();
  });

  it('is replaced by the file that is chosen for it, and by no later one', async () => {
    await withRefused('bad.zip', 'worse.zip');
    const [bad] = refused;
    await press('Choose another file: bad.zip');
    choose(file('new.zip', 'new'), file('more.pdf', 'more'));
    await settle(() => bodies('files/add').length === 5);
    expect(bodies('files/add').map(({ replaces }) => replaces)).toEqual([
      ...[undefined, undefined, undefined],
      ...[bad?.id, undefined],
    ]);
    await says('3 of 3 files have arrived.');
    expect(text()).not.toContain('bad.zip');
    expect(button('Choose another file: worse.zip')).toBeTruthy();
  });

  it.each(['on its way', 'not known yet'])(
    'is there again when the file in its place is removed while it is %s',
    async (how) => {
      await withRefused('bad.zip');
      let known: (() => void) | undefined;
      if (how === 'on its way') {
        store = () => 'waits';
      } else {
        instead['files/add'] = (body: Record<string, unknown>) => {
          const said = answer('files/add', body);
          // The answer is on its way when somebody removes the file.
          return known
            ? said
            : new Promise(
                (resolve) =>
                  (known = () => {
                    resolve(said);
                  }),
              );
        };
      }
      await press('Choose another file: bad.zip');
      choose(file('new.zip', 'new'));
      await settle(() => (how === 'on its way' ? calls.length > 0 : known !== undefined));
      if (how === 'on its way') {
        await settle(() => screen.queryByRole('button', { name: /Choose another/ }) === null);
      }
      if (how === 'not known yet') {
        // The same press again gives the same file.
        instead['files/add'] = () => Response.json({ file: files.at(-1)?.id });
      }
      await press('Remove new.zip');
      known?.();
      await settle(() => bodies('remove').length === 1);
      await settle(() => screen.queryByRole('button', { name: /Choose another/ }) !== null);
      expect(text()).not.toContain('new.zip');
      await press('Send records');
      expect(text()).toContain('Replace the refused file, or choose "Continue without it".');
      expect(bodies('send')).toEqual([]);
    },
  );

  it('is replaced by a file whose upload had stopped before, too', async () => {
    const half = crypto.randomUUID();
    files.push({
      ...{ id: half, name: 'new.zip', size: 3, modified: 1000, partSize: PART },
      ...{ state: 'UPLOADING', begun: [1], late: false },
    });
    await open();
    choose(file('bad.zip'));
    await says('1 of 2 files have arrived.');
    refuse('bad.zip', 'PASSWORD');
    await pass(5000);
    const [bad] = refused;
    await press('Choose another file: bad.zip');
    choose(file('new.zip', 'new'));
    await says('1 of 1 file has arrived.');
    expect(bodies('continue').map(({ replaces }) => replaces)).toEqual([bad?.id]);
    expect(text()).not.toContain('bad.zip');
  });

  it('that was given up when choosing is not replaced by the next file', async () => {
    await withRefused('bad.zip');
    await press('Choose another file: bad.zip');
    await press('Add another file');
    choose(file('more.pdf', 'more'));
    await says('2 of 2 files have arrived.');
    expect(bodies('files/add').at(-1)).not.toHaveProperty('replaces');
    expect(button('Choose another file: bad.zip')).toBeTruthy();
  });

  it('can not be left out when it is the only one', async () => {
    await open();
    choose(file('bad.zip'));
    await says('1 of 1 file has arrived.');
    refuse('bad.zip', 'PASSWORD');
    await pass(5000);
    expect(screen.queryByRole('button', { name: /^Continue without/ })).toBeNull();
    expect(button('Choose another file: bad.zip')).toBeTruthy();
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    expect(text()).toContain('Add at least one file.');
  });

  it.each([
    [() => problem(409, 'last-file'), "bad.zip wasn't left out, because there's no other file"],
    [() => problem(500, 'internal'), "We don't know whether bad.zip was left out."],
    [() => problem(404, 'not-found'), 'Continue without it'],
  ])('stays when the server does not leave it out', async (said, words) => {
    await withRefused('bad.zip');
    instead['leave-out'] = said;
    await press('Continue without it: bad.zip');
    await press('Leave it out');
    await says(words);
    expect(text()).not.toContain('This record is incomplete');
  });

  it('that nobody saw before Send is shown then', async () => {
    await open();
    choose(file('bad.zip'), file('good.pdf', 'fine'));
    await says('2 of 2 files have arrived.');
    fillIn('Priya Invented', 'Full record');
    refuse('bad.zip', 'PASSWORD');
    instead.send = () => problem(409, 'files-refused');
    await press('Send records');
    await says('Replace the refused file, or choose "Continue without it".');
    expect(button('Continue without it: bad.zip')).toBeTruthy();
  });
});

describe('files that were sent', () => {
  beforeEach(() => {
    HTMLDialogElement.prototype.showModal = vi.fn(function (this: HTMLDialogElement) {
      this.open = true;
    });
    HTMLDialogElement.prototype.close = vi.fn(function (this: HTMLDialogElement) {
      this.open = false;
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  /** One that is fine, and those that aren't accepted after they were sent. */
  async function asked(...bad: string[]) {
    await open();
    choose(file('good.pdf'), ...bad.map((name) => file(name, name.slice(0, 2))));
    await says(`${String(bad.length + 1)} of ${String(bad.length + 1)} files have arrived.`);
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    passed('good.pdf');
    bad.forEach((name) => {
      refuse(name, 'PASSWORD');
    });
    await pass(5000);
  }
  const alerts = () => screen.getAllByRole('alert').map((one) => one.textContent);
  const countOf = (what: string) => bodies(what).length;
  const ids = (what: string) =>
    server.mock.calls.map(([{ url }]) => url).filter((url) => url.endsWith(what));

  it('can go on without the refused ones, after a warning that names each', async () => {
    await asked('one.zip', 'two.zip');
    expect(alerts()).toContain(
      "We couldn't accept 2 of your files. Send the others, or replace them.",
    );
    expect(text()).toMatch(/Please choose before .+ Without an answer, we delete all/);
    await press('Send the others');
    const dialog = within(screen.getByRole('dialog', { name: 'The record will be incomplete' }));
    expect(
      dialog.getByText(
        "one.zip and two.zip won't be sent. We'll tell Red Gum Clinic that 2 files were left out, and it may ask you for them later.",
      ),
    ).toBeTruthy();
    fireEvent.click(dialog.getByRole('button', { name: 'Go back' }));
    expect(ids('leave-out')).toHaveLength(0);
    await press('Send the others');
    // One that nobody saw isn't answered about.
    files.push({
      ...{ id: crypto.randomUUID(), name: 'new.zip', size: 3, modified: 5, partSize: PART },
      ...{ state: 'CHECKING', begun: [], late: false },
    });
    refuse('new.zip', 'VIRUS');
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', { name: 'Send the others' }),
    );
    await settle(() => ids('leave-out').length === 2);
    await says("We couldn't accept 1 of your files.");
    expect(text()).toContain('This record is incomplete');
    expect(document.activeElement?.textContent).toContain('one.zip was left out.');
    await press('Send the others');
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', { name: 'Send the others' }),
    );
    await says(SENT);
    expect(text()).toContain(
      "new.zip was left out. Not accepted: we found a virus. We'll tell Red Gum Clinic.",
    );
    expect(screen.queryByRole('button', { name: 'Replace files' })).toBeNull();
    // Everything has ended, so nobody asks any more.
    const now = looks();
    await pass(300_000);
    expect(looks()).toBe(now);
  });

  it('can be taken back to replace one, and sent again', async () => {
    await asked('bad.zip');
    await press('Replace files');
    await settle(() => screen.queryByRole('button', { name: 'Send records' }) !== null);
    expect(document.activeElement?.textContent).toContain('bad.zip');
    // Whoever did it knows why, and the others are still there.
    expect(text()).not.toContain('Please add them again');
    expect(text()).toContain('No viruses found');
    expect(text()).not.toContain('Somebody else sent');
    // It can be answered in another way again, too.
    expect(screen.getByRole('button', { name: "I can't send this" })).toBeTruthy();
    const [input] = document.querySelectorAll('input[type=file]');
    await press('Choose another file: bad.zip');
    fireEvent.change(input ?? document, { target: { files: [file('better.zip', 'better')] } });
    await says('2 of 2 files have arrived.');
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    const [first, second] = bodies('send');
    expect(second?.press).not.toBe(first?.press);
    expect(text()).not.toContain('bad.zip');
  });

  it('say so when nobody knows whether the answer arrived, and it can be given again', async () => {
    await asked('bad.zip');
    instead['files/take-back'] = () => Promise.reject(new TypeError('lost'));
    await press('Replace files');
    await says("We don't know whether your answer arrived. Please try again.");
    delete instead['files/take-back'];
    await press('Replace files');
    await settle(() => screen.queryByRole('button', { name: 'Send records' }) !== null);
    expect(text()).not.toContain("We don't know whether your answer arrived");
  });

  it('show how it is now when a colleague answered first', async () => {
    await asked('bad.zip');
    // The server takes nothing back then, and says how it is.
    instead['files/take-back'] = () => {
      refused.forEach((one) => (one.leftOut = true));
      return list();
    };
    await press('Replace files');
    await says(SENT);
    expect(text()).toContain('bad.zip was left out.');
    expect(text()).not.toContain("We don't know whether");
    // The button is gone, so the keyboard goes on where the page says why.
    const words = 'Somebody else has already answered, so your answer changed nothing.';
    expect(document.activeElement?.textContent).toBe(words);
    files.forEach((one) => (one.late = true));
    await pass(10_000);
    expect(text()).toContain(words);
  });

  /** Presses it, and says yes to the warning when there is one. */
  async function answerWith(name: string) {
    await press(name);
    const dialog = screen.queryByRole('dialog');
    if (dialog) {
      fireEvent.click(within(dialog).getByRole('button', { name }));
      await pass(0);
    }
  }
  const BOTH = [
    ['Send the others', 'leave-out'],
    ['Replace files', 'files/take-back'],
  ] as const;

  it.each(
    BOTH.flatMap(([name, what]) => [
      [name, what, () => problem(429, 'too-many-calls'), 'too much traffic from your network'],
      [name, what, () => problem(500, 'internal'), "We don't know whether your answer arrived."],
      [name, what, () => problem(503, 'temporarily-unavailable'), "We don't know whether"],
      [name, what, () => problem(409, 'files-closed'), "Your answer wasn't taken"],
      [name, what, () => problem(409, 'uploads-off'), "Your answer wasn't taken"],
    ]),
  )('say why "%s" was refused (%#)', async (name, what, said, words) => {
    await asked('bad.zip');
    instead[what] = said;
    await answerWith(name);
    await says(words);
    // It can be answered again, and the keyboard is still there.
    expect(button(name).getAttribute('aria-disabled')).toBe('false');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(text()).not.toMatch(/This record is incomplete/);
    instead = {};
    await answerWith(name);
    await settle(() => screen.queryByRole('button', { name: 'Replace files' }) === null);
    expect(text()).not.toContain(words);
  });

  it('say that the refused ones can only be replaced when no other one is left', async () => {
    await asked('bad.zip');
    instead['leave-out'] = () => problem(409, 'last-file');
    refuse('good.pdf', 'DAMAGED');
    await answerWith('Send the others');
    await says("The others can't be sent, because there's no other file left.");
    expect(screen.queryByRole('button', { name: 'Send the others' })).toBeNull();
    expect(button('Replace files')).toBeTruthy();
  });

  it.each(BOTH)('say what happened when the time was over before "%s"', async (name, what) => {
    await asked('bad.zip');
    instead[what] = () => {
      instead = {};
      files = [];
      giveBack('NO_ANSWER');
      return name === 'Replace files' ? list() : problem(409, 'last-file');
    };
    await answerWith(name);
    const words = 'The time to answer is over, so we deleted your files. Please add them again.';
    await says(words);
    expect(document.activeElement?.textContent).toBe(words);
    expect(text()).not.toMatch(/Your files were sent|can't be sent/);
  });

  it.each(BOTH)(
    'forget that "%s" got lost as soon as they show what it did',
    async (name, what) => {
      await asked('bad.zip');
      instead[what] = () => {
        instead = {};
        if (name === 'Replace files') {
          giveBack('REPLACING');
        } else {
          refused.forEach((one) => (one.leftOut = true));
        }
        throw new TypeError('lost');
      };
      await answerWith(name);
      await settle(() => screen.queryByRole('button', { name: 'Replace files' }) === null);
      await pass(0);
      expect(text()).not.toContain("We don't know whether");
      expect(document.activeElement?.textContent).toContain('bad.zip');
      if (name === 'Replace files') {
        await press('Continue without it: bad.zip');
        await press('Leave it out');
        fillIn('Priya Invented', 'Full record');
        await press('Send records');
        await says(SENT);
        expect(text()).not.toContain("We don't know whether");
      }
    },
  );

  it.each([true, false])('say that nothing is sent once a colleague took them back', async (is) => {
    await asked('bad.zip', 'two.zip');
    giveBack('REPLACING');
    if (is) {
      await answerWith('Send the others');
      // Whoever took them back decides about the rest.
      expect(ids('leave-out')).toHaveLength(1);
    } else {
      button('Replace files').focus();
      await pass(10_000);
    }
    const words = 'Nothing is sent at the moment, because somebody else took the files back';
    await says(words);
    expect(document.activeElement?.textContent).toContain(words);
    expect(text()).not.toMatch(/Your files were sent/);
    await press('Continue without it: two.zip');
    await press('Leave it out');
    await says('two.zip');
    expect(text()).not.toContain(words);
  });

  it('close the warning when a colleague answered, and open none by themselves', async () => {
    await asked('bad.zip');
    // Somebody who didn't send them here, while another check still goes on.
    leave();
    files.forEach((one) => (one.state = 'CHECKING'));
    await open();
    button('Send the others').focus();
    await press('Send the others');
    expect(screen.getByRole('dialog')).toBeTruthy();
    refused.forEach((one) => (one.leftOut = true));
    await pass(10_000);
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.activeElement?.textContent).toContain('bad.zip was left out.');
    files.push({
      ...{ id: crypto.randomUUID(), name: 'new.zip', size: 3, modified: 5, partSize: PART },
      ...{ state: 'CHECKING', begun: [], late: false },
    });
    refuse('new.zip', 'VIRUS');
    await pass(60_000);
    await says("We couldn't accept 1 of your files.");
    expect(screen.queryByRole('dialog')).toBeNull();
    await press('Send the others');
    expect(screen.getByRole('dialog').textContent).toContain("new.zip won't be sent.");
  });

  it('can be answered in another way again, also when that could not be read at first', async () => {
    await asked('bad.zip');
    instead.request = () => problem(500, 'internal');
    await press('Replace files');
    await settle(() => screen.queryByRole('button', { name: 'Send records' }) !== null);
    await pass(20_000);
    expect(screen.queryByRole('button', { name: "I can't send this" })).toBeNull();
    delete instead.request;
    await pass(60_000);
    expect(button("I can't send this")).toBeTruthy();
    const now = countOf('request');
    await pass(600_000);
    expect(countOf('request')).toBe(now);
  });

  it.each([
    ['ALL_REFUSED', "We couldn't accept your files. Please add them again."],
    ['NO_ANSWER', 'The time to answer is over, so we deleted your files. Please add them again.'],
    [
      'NOT_CHECKED',
      "We couldn't finish checking your files, so we deleted them. Please add them again.",
    ],
  ])('that came back (%s) are named so, also to those who come later', async (why, words) => {
    await asked('bad.zip');
    files = [];
    giveBack(why);
    await pass(10_000);
    await says(words);
    expect(text()).not.toMatch(/We have your files|Your files were sent/);
    expect(document.activeElement?.textContent).toBe(words);
    expect(text()).toContain('Not accepted: this ZIP has a password');
    // It still stops Send, so the page says what to do about it.
    const each = "For each file that wasn't accepted, choose another file.";
    expect(text()).toContain(each);
    leave();
    await open();
    expect(alerts()).toContain(words);
    // The page was opened just now, so its title is read first.
    expect(document.activeElement?.tagName).toBe('H1');
    choose(file('new.pdf'));
    await says('1 of 1 file has arrived.');
    expect(text()).not.toContain(words);
    expect(text()).toContain(each);
    await press('Continue without it: bad.zip');
    await press('Leave it out');
    await says('This record is incomplete');
    expect(text()).not.toContain(each);
  });

  it('are asked about while a question waits, and that is no activity', async () => {
    await asked('bad.zip');
    await pass(300_000);
    const now = looks();
    const active = bodies('active').length;
    await pass(300_000);
    expect(looks()).toBe(now + 10);
    expect(bodies('active')).toHaveLength(active);
    seen('hidden');
    await pass(300_000);
    expect(looks()).toBe(now + 10);
    seen('visible');
    await pass(0);
    expect(looks()).toBe(now + 11);
  });

  it('of which none was accepted can only be replaced', async () => {
    await open();
    choose(file('bad.zip'));
    await says('1 of 1 file has arrived.');
    fillIn('Priya Invented', 'Full record');
    await press('Send records');
    await says(SENT);
    refuse('bad.zip', 'VIRUS');
    await pass(5000);
    expect(alerts()).toContain("We couldn't accept your files. Please add them again.");
    expect(screen.queryByRole('button', { name: 'Send the others' })).toBeNull();
    await press('Replace files');
    await settle(() => screen.queryByRole('button', { name: 'Send records' }) !== null);
  });
});

describe('the page', () => {
  it('forgets every name when the request closes', async () => {
    store = () => 'waits';
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    instead.part = instead.files = () => problem(401, 'not-signed-in');
    instead['links/open'] = () =>
      Response.json({
        ...{ link: LINK, state: 'STOPPED', practice: RED_GUM, codesSent: 0, codeSent: false },
        ...{ codeOpen: false, rememberDays: 30 },
      });
    const end = vi.spyOn(calls[0] ?? new Call(), 'abort');
    await pass(5000);
    await says('This request has ended');
    expect(text()).not.toContain('letters.pdf');
    expect(end).toHaveBeenCalled();
  });

  it('forgets them when it is put away, too', async () => {
    store = () => 'waits';
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    const end = vi.spyOn(calls[0] ?? new Call(), 'abort');
    fireEvent(window, new Event('pagehide'));
    expect(text()).not.toContain('letters.pdf');
    expect(end).toHaveBeenCalled();
  });

  it('keeps an upload going while somebody looks at another answer', async () => {
    store = () => 'waits';
    await open();
    choose(file('letters.pdf', 'abc'));
    await settle(() => calls.length === 1);
    await press("I can't send this");
    act(() => {
      calls[0]?.end(200);
    });
    await settle(() => files[0]?.state === 'CHECKING');
    await press('Go back');
    await says('1 of 1 file has arrived.');
  });

  it('asks for the list again when it could not be read', async () => {
    instead.files = () => Promise.reject(new TypeError('failed'));
    await open();
    await says("We couldn't get the list of files.");
    delete instead.files;
    await press('Try again');
    await says('Drop the records here');
  });

  it('says to phone when nobody can add files', async () => {
    limits.endings = [];
    await open();
    expect(text()).toContain("Files can't be added at the moment. Please phone Red Gum Clinic");
    leave();
    instead.files = () => problem(409, 'uploads-off');
    await open();
    await says("You can't send the records on this page yet.");
    leave();
    delete instead.files;
    isOpen = false;
    await open();
    await says("Files can't be added to this request at the moment.");
    expect(screen.queryByRole('button', { name: 'Send records' })).toBeNull();
  });

  it('shows sizes as a computer does', async () => {
    limits.size = 500 * MB;
    files = [
      {
        ...{ id: crypto.randomUUID(), name: 'a.pdf', size: 2.5 * MB, modified: 1, partSize: PART },
        ...{ state: 'CHECKING', begun: [], late: false },
      },
    ];
    await open();
    expect(text()).toContain('up to 500 MB together');
    expect(
      within(screen.getByRole('list', { name: 'Files' })).getByRole('listitem').textContent,
    ).toContain('a.pdf (2.5 MB)');
  });
});

describe('an answer that comes after somebody left', () => {
  /** Holds the answer to one call back until the test lets it go. */
  function late(what: string) {
    let letGo: ((answer: Response) => void) | undefined;
    instead[what] = () =>
      new Promise((resolve) => {
        letGo = resolve;
      });
    return {
      isAsked: () => letGo !== undefined,
      comes: async (answer: Response) => {
        letGo?.(answer);
        await settle(() => true);
        await pass(0);
      },
    };
  }

  /** The same page with another link, whose files are other ones. */
  async function openAnother() {
    fireEvent(window, new Event('pagehide'));
    instead = {};
    files = [];
    window.history.replaceState(null, '', '/upload#invented-token_2');
    fireEvent(window, new Event('hashchange'));
    await settle(() => true);
    await says('Drop the records here');
  }

  it.each([
    ['remove', 401],
    ['remove', 200],
    ['send', 401],
    ['send', 200],
    ['add', 401],
    ['add', 200],
  ])('to %s changes nothing (%i)', async (what, status) => {
    await open();
    const isAdd = what === 'add';
    const call = late(isAdd ? 'files/add' : what);
    if (isAdd) {
      choose(file('letters.pdf', 'abc'));
      await settle(call.isAsked);
      // Now it is asked once more, only to be removed.
      const again = late('files/add');
      await press('Remove letters.pdf');
      await settle(again.isAsked);
      await openAnother();
      asked = [];
      await again.comes(
        status === 401
          ? problem(401, 'not-signed-in')
          : Response.json({ file: crypto.randomUUID() }),
      );
    } else {
      instead = {};
      choose(file('letters.pdf', 'abc'));
      await says('1 of 1 file has arrived.');
      const held = late(what);
      if (what === 'send') {
        fillIn('Priya Invented', 'Full record');
      }
      await press(what === 'send' ? 'Send records' : 'Remove letters.pdf');
      await settle(held.isAsked);
      await openAnother();
      asked = [];
      await held.comes(
        status === 401
          ? problem(401, 'not-signed-in')
          : what === 'send'
            ? Response.json({
                ...{ open: false, files: [], limits },
                sent: { at: '2026-12-24T01:00:00Z', name: 'Priya Invented', kind: 'FULL' },
              })
            : nothing(),
      );
    }
    // Neither closed nor sent, and nothing was asked for the one that was left.
    expect(text()).toContain('Drop the records here');
    expect(text()).not.toContain(SENT);
    expect(text()).not.toContain('letters.pdf');
    expect(button("I can't send this")).toBeTruthy();
    expect(asked).toEqual([]);
  });
});
