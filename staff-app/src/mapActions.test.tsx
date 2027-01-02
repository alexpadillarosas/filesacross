import { act, cleanup, fireEvent, render } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, expectTypeOf, it, vi } from 'vitest';
import type { RequestEndpoint, RequestPathElsewhere } from './api/requestActions';
import { App } from './App';
import { forgetMap } from './features/map/keptMap';
import { forgetNotes } from './features/requests/keptNote';
import './i18n';
import words from './i18n/en-AU.json';
import { longDate } from './shared/dates';
import { isolated } from './shared/isolated';
import { PRIMEREACT } from './shared/primereact';
import {
  answersIn,
  json,
  PAPER,
  PRACTICE,
  problem,
  requestIn,
  saved,
  scanFile,
  scanIn,
  SITUATION_OF,
  SITUATIONS,
  WORDS_ABOUT_PATIENT,
  type Answer,
  type Situation,
} from './testing/inventedRequests';

/**
 * Whatever somebody can do on the page of a Request, the Map offers too, through the same endpoint
 * (Story 8.3). A new endpoint about Requests doesn't compile until it has a row here.
 */

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(input: Request | string, init?: RequestInit) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

interface Asked {
  what: string;
  body: unknown;
}
let answers: Record<string, Answer>;
let asked: Asked[];

const PAGE = '/requests/one';
const PANEL = '/map/one';

const pass = (milliseconds = 0) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
const isSeen = (one: Element) => !one.closest('[hidden]');
/** By its words, because looking for a role takes long on a page with so much on it. */
const seen = (kind: string, name: string) =>
  [...document.querySelectorAll<HTMLElement>(kind)].find(
    (one) => isSeen(one) && one.textContent.trim() === name,
  );
const field = (name: string) => {
  const label = [...document.querySelectorAll('label')].find(
    (one) => isSeen(one) && one.textContent.trim() === name,
  );
  return label?.control;
};
async function press(name: string) {
  const button = seen('button', name);
  if (!button) {
    throw new Error(`There is no button "${name}"`);
  }
  fireEvent.click(button);
  await pass();
}
async function fill(name: string, value: string) {
  const one = field(name);
  if (!one) {
    throw new Error(`There is no field "${name}"`);
  }
  fireEvent.change(one, { target: { value } });
  await pass();
}

type Way =
  /** Somebody presses it. */
  | {
      how: 'pressed';
      in: Situation;
      press: () => Promise<void>;
      answer?: unknown;
      /** What the server says to other questions then. */
      also?: Record<string, Answer>;
      isShort: boolean;
    }
  /** The page asks for it by itself. */
  | { how: 'itself'; in: Situation }
  /** It is about all of them, or about new ones, and never about one that is there. */
  | { how: 'list' }
  /** It has a page of its own, and this link leads there. */
  | { how: 'longer'; in: Situation; link: string; to: string };

const end = async (kind: 'withdraw' | 'close') => {
  await press(words.stop[kind]);
  if (kind === 'close') {
    await fill(words.stop.reason, 'NOT_NEEDED');
  }
  await press(words.stop[`${kind}Now`]);
};
const rightWords = {
  yes: words.right.yes_other.replace('{{patient}}', isolated(requestIn('toConfirm').patient)),
};
const ASK_RIGHT = words.wrong.ask.replace(
  '{{practice}}',
  isolated(requestIn('roundWaits').oldPractice.name),
);
const patientCheck = {
  ...{ version: 5, state: 'RECORDED', kind: 'MATCHED', by: 'Robin' },
  at: '2026-12-24T01:00:00Z',
};
/** Also while names are hidden, without "Show details". */
const SHORT = { how: 'pressed', isShort: true } as const;
/** About the Patient, so "Show details" comes first then. */
const LONG = { how: 'pressed', isShort: false } as const;
const FORM = {
  how: 'longer',
  in: 'toSign',
  link: words.requests.toForm,
  to: '/prepare/pack',
} as const;

type WayOf<Endpoint> = Endpoint extends `${string}{${'request' | 'pack'}}${string}`
  ? Exclude<Way, { how: 'list' }>
  : Way;

const paper = (path: string) => `POST practices/${PRACTICE}/requests/one/paper-form/${path}`;
const withScan = (file: object, more: object = {}) => ({
  [PAPER]: json(scanIn({ file: scanFile(file), ...more })),
});
const realSetImmediate = setImmediate;
const realNow = performance.now.bind(performance);
/** The one that the server knows already, when it has begun to arrive. */
async function choose() {
  const input = document.querySelector('input[type=file]');
  if (!input) {
    throw new Error('There is no place for a file');
  }
  // The checksums are made outside of this thread, so the invented clock can't say when, and a busy
  // computer takes its time. So only the turns after the last one count.
  let calculating = 0;
  const digest = crypto.subtle.digest.bind(crypto.subtle);
  const counted = vi.spyOn(crypto.subtle, 'digest').mockImplementation(async (...given) => {
    calculating++;
    try {
      return await digest(...given);
    } finally {
      calculating--;
    }
  });
  const files = [new File(['scan'], 'scan.pdf', { lastModified: 1 })];
  fireEvent.change(input, { target: { files } });
  const start = realNow();
  for (let turns = 0; turns < 20; turns = calculating === 0 ? turns + 1 : 0) {
    if (realNow() - start > 8000) {
      throw new Error(`After 8 seconds, ${calculating} checksums of the scan aren't finished`);
    }
    await act(() => new Promise<void>((resolve) => realSetImmediate(resolve)));
  }
  counted.mockRestore();
}
const begun = (arrived: number[]) => ({
  ...withScan({ state: 'UPLOADING' }),
  [paper('files/file-1/continue')]: json({ arrived, whole: false }),
});

const WAYS: { [Endpoint in RequestEndpoint]: WayOf<Endpoint> } = {
  'POST requests/list': { how: 'list' },
  'POST requests/search': { how: 'list' },
  'GET requests/open': { how: 'list' },
  'GET requests/open/mark': { how: 'list' },
  'GET needs-you': { how: 'list' },
  'GET needs-you/mark': { how: 'list' },
  'POST signing-packs': { how: 'list' },
  'POST signing-packs/{pack}': FORM,
  'POST signing-packs/{pack}/open': FORM,
  'POST signing-packs/{pack}/appointment': FORM,
  'POST requests/{request}/open': { how: 'itself', in: 'sent' },
  'GET signing-packs/{pack}/form': { how: 'itself', in: 'toSign' },
  'POST signing-packs/{pack}/form/code': {
    ...{ ...SHORT, in: 'toSign', press: () => press(words.signing.show.TABLET) },
    answer: { form: 'form', address: 'https://secure.example/form#code', secondsLeft: 600 },
  },
  'POST signing-packs/{pack}/form/email': {
    ...{ ...LONG, in: 'toSign', press: () => press(words.emailForm.send) },
  },
  'POST requests/{request}/send': {
    ...{ ...SHORT, in: 'toSend', press: () => press(words.sending.send) },
  },
  'POST requests/{request}/send-again': {
    ...{ ...SHORT, in: 'toSendAgain', press: () => press(words.sending.sendAgain) },
  },
  'POST requests/{request}/undo': {
    ...{ ...SHORT, in: 'leaving', press: () => press(words.sending.undo) },
  },
  'POST requests/{request}/resume': {
    ...{ ...SHORT, in: 'asksForHelp', press: () => press(words.answer.resume) },
  },
  'POST requests/{request}/pause': {
    ...SHORT,
    in: 'pausable',
    press: async () => {
      await press(words.pause.start);
      await fill(words.pause.day, '15/1/2027');
      await press(words.pause.start);
    },
  },
  'POST requests/{request}/pause/end': {
    ...{ ...SHORT, in: 'paused', press: () => press(words.pause.end) },
  },
  'POST requests/{request}/unlock': {
    ...{ ...SHORT, in: 'locked', press: () => press(words.linkLock.unlock) },
  },
  'POST requests/{request}/extend': {
    ...SHORT,
    in: 'extendable',
    press: () => press(words.linkTime.extend.replace('{{day}}', longDate('2027-03-22', 'en-AU'))),
  },
  'POST requests/{request}/call-again': {
    ...SHORT,
    in: 'refused',
    press: async () => {
      await press(words.needsYou.callAgain);
      await fill(words.needsYou.day, '5/1/2027');
      await press(words.needsYou.save);
    },
  },
  'POST requests/{request}/told': {
    ...{ ...SHORT, in: 'tellSigner' },
    press: async () => {
      await press(words.needsYou.told);
      await press(words.needsYou.toldYes);
    },
  },
  'POST requests/{request}/withdraw': { ...SHORT, in: 'sent', press: () => end('withdraw') },
  'POST requests/{request}/close': { ...SHORT, in: 'toSign', press: () => end('close') },
  'POST requests/{request}/reopen': {
    ...{ ...SHORT, in: 'reopenable', press: () => press(words.reopen.open) },
  },
  'POST signing-packs/{pack}/patient-check': {
    ...LONG,
    in: 'toSign',
    press: async () => {
      await fill(words.patientCheck.field, 'MATCHED');
      await fill(words.patientCheck.known, 'yes');
      await press(words.patientCheck.record);
    },
    answer: patientCheck,
  },
  'POST signing-packs/{pack}/patient-check/withdraw': {
    ...{ ...LONG, in: 'toSend', press: () => press(words.patientCheck.withdraw) },
    answer: { ...patientCheck, state: 'WITHDRAWN' },
  },
  'POST signing-packs/{pack}/signer-check': {
    ...LONG,
    in: 'toSend',
    press: async () => {
      await fill(words.signer.field, 'Told us about a passport');
      await press(words.signer.record);
    },
    answer: { version: 1, seen: 'Told us about a passport', at: patientCheck.at },
  },
  'POST signing-packs/{pack}/signed-form/open': {
    ...{ ...LONG, in: 'toSend', press: () => press(words.signedForm.save), answer: 'A file' },
  },
  'GET requests/{request}/paper-form': { how: 'itself', in: 'toSign' },
  'POST requests/{request}/paper-form/print': {
    ...{ how: 'longer', in: 'toSign', link: words.paper.printForm, to: '/requests/one/form' },
  },
  'POST requests/{request}/paper-form/files/add': {
    ...LONG,
    in: 'toSign',
    press: async () => {
      await press(words.paper.attach);
      await choose();
    },
    answer: { file: 'file-1' },
    also: { [paper('files/file-1/part')]: problem(409, 'files-closed') },
  },
  'POST requests/{request}/paper-form/files/{file}/continue': {
    ...{ ...LONG, in: 'toSign', press: choose, answer: { arrived: [1], whole: true } },
    also: { ...begun([]), [paper('files/add')]: problem(409, 'uploads-off') },
  },
  'POST requests/{request}/paper-form/files/{file}/part': {
    ...{ ...LONG, in: 'toSign', press: choose },
    answer: { address: 'https://store.example/part' },
    also: { ...begun([]), 'PUT https://store.example/part': saved },
  },
  'POST requests/{request}/paper-form/files/{file}/finish': {
    ...{ ...LONG, in: 'toSign', press: choose, also: begun([1]) },
  },
  'POST requests/{request}/paper-form/files/{file}/remove': {
    ...{ ...LONG, in: 'toSign', press: () => press(words.paper.remove), also: withScan({}) },
  },
  'POST requests/{request}/paper-form/look': {
    ...{ ...LONG, in: 'toSign', press: () => press(words.paper.save), also: withScan({}) },
    answer: 'A file',
  },
  'POST requests/{request}/paper-form/confirm': {
    ...{ ...LONG, in: 'toSign', press: () => press(words.paper.confirm) },
    also: withScan({}, { lookedAt: true }),
  },
  'POST requests/{request}/paper-form/signer-check': {
    ...LONG,
    in: 'signedOnPaper',
    press: async () => {
      await fill(words.signer.field, 'Told us about a passport');
      await press(words.signer.record);
    },
    answer: { version: 1, seen: 'Told us about a passport', at: patientCheck.at },
  },
  'POST requests/{request}/files/{file}/download': {
    ...{ ...LONG, in: 'arrived', press: () => press(words.record.download) },
    answer: { address: 'https://store.example/file', firstDownloadedAt: patientCheck.at },
  },
  'POST requests/{request}/right-patient': {
    ...LONG,
    in: 'toConfirm',
    press: async () => {
      await press(rightWords.yes);
      await press(words.right.now);
    },
  },
  'POST requests/{request}/wrong-patient': {
    ...{ ...LONG, in: 'toConfirm' },
    press: async () => {
      await press(words.wrong.button_other);
      const [, someoneElses, , theirs] = document.querySelectorAll('input[type=radio]');
      for (const one of [someoneElses, theirs].filter((it) => it !== undefined)) {
        fireEvent.click(one);
      }
      await pass();
      const names = requestIn('toConfirm').rounds.flatMap(({ files }) =>
        files.map((one) => one.name),
      );
      const block = words.wrong.blockOne_one.replace('{{file}}', isolated(names.at(0) ?? ''));
      await press(block.replace('{{count}}', '1'));
    },
    answer: { asked: 'SENT', missing: [], oldPracticeTold: false, downloadedBy: [] },
  },
  'POST requests/{request}/wrong-patient/ask': {
    ...{ ...SHORT, in: 'roundWaits' },
    press: () => press(ASK_RIGHT),
  },
  'POST requests/{request}/more-files': {
    ...LONG,
    in: 'toAskForMore',
    press: async () => {
      await press(words.more.button);
      await fill(words.more.field, 'Page 2');
      await press(words.more.send);
    },
  },
  'POST requests/{request}/notes': {
    ...LONG,
    in: 'sent',
    press: async () => {
      await fill(words.note.box, 'They called back');
      await press(words.note.save);
    },
  },
  'POST requests/{request}/notes/earlier': {
    ...{ ...LONG, in: 'sent', press: () => press(words.note.more) },
    answer: { notes: [], moreNotes: false },
  },
  'POST requests/{request}/notes/{note}/delete': {
    ...LONG,
    in: 'sent',
    press: async () => {
      const button = [...document.querySelectorAll('button')].find((one) =>
        one.textContent.startsWith('Delete the note by'),
      );
      await press(button?.textContent ?? 'Delete the note');
      await press(words.note.deleteNow);
    },
  },
  'POST requests/{request}/history': {
    ...{ ...LONG, in: 'sent', press: () => press(words.history.more) },
    answer: { history: [], moreHistory: false },
  },
  'GET requests/{request}/viewed-by': {
    ...{ ...LONG, in: 'sent', press: () => press(words.viewed.show) },
    answer: { openings: [], more: false },
  },
};

const addressOf = (endpoint: string) => {
  const [method = '', path = ''] = endpoint.split(' ');
  const ids = { '{request}': 'one', '{pack}': 'pack', '{note}': 'note', '{file}': 'file-1' };
  const rest = Object.entries(ids).reduce((now, [name, id]) => now.replace(name, id), path);
  return `${method} practices/${PRACTICE}/${rest}`;
};
const RANDOM = /[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}/g;

async function open(
  address: string,
  situation: Situation,
  role?: string,
  more: Record<string, Answer> = {},
) {
  cleanup();
  forgetNotes();
  forgetMap();
  answers = { ...answers, ...answersIn(situation, role), ...more };
  asked = [];
  window.history.replaceState(null, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass();
  // What the page asks by itself once it is there.
  await pass();
}
/** What went to the server for it, without what is another one each time. */
const askedFor = (endpoint: string) =>
  asked
    .filter(({ what }) => what.split('?')[0] === addressOf(endpoint))
    .map((one) => JSON.stringify(one).replace(RANDOM, 'random'));
/** Every page that the questions of this opening name. The server counts each one once. */
const pages = () => [
  ...new Set(
    asked.flatMap(({ body }) =>
      body !== null && typeof body === 'object' && 'page' in body ? [body.page] : [],
    ),
  ),
];
const rows = Object.entries(WAYS) as [RequestEndpoint, Way][];
const pressed = rows.flatMap(([endpoint, way]) =>
  way.how === 'pressed' ? [[endpoint, way] as const] : [],
);
const answerTo = ({ answer }: (typeof pressed)[number][1]): Answer =>
  answer === undefined ? saved : json(answer);

beforeEach(() => {
  vi.useFakeTimers();
  localStorage.clear();
  answers = {};
  asked = [];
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
  URL.createObjectURL = () => 'blob:invented';
  URL.revokeObjectURL = () => undefined;
  // The link that saves a file goes nowhere here.
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockReturnValue();
  server.mockImplementation(async (input, init) => {
    // A part of a scan goes to the store, and not through the client of our own server.
    const isPart = typeof input === 'string';
    const request = isPart ? new Request(input, { method: init?.method ?? 'GET' }) : input;
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    asked.push({ what, body: JSON.parse((await request.clone().text()) || 'null') as unknown });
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

describe('nothing is forgotten', () => {
  it('about one Request at another address', () => {
    expectTypeOf<RequestPathElsewhere>().toBeNever();
  });

  it.each(Object.entries(SITUATION_OF))('about one that is %s', (status, situation) => {
    expect(SITUATIONS[situation].status).toBe(status);
  });
});

describe('the same press asks the server the same', () => {
  it.each(pressed)('%s', async (endpoint, way) => {
    const found: string[][] = [];
    for (const address of [PAGE, PANEL]) {
      await open(address, way.in, undefined, way.also);
      answers[addressOf(endpoint)] = answerTo(way);
      await way.press();
      found.push(askedFor(endpoint));
      expect(pages()).toHaveLength(1);
    }
    expect(found[0]).toHaveLength(1);
    expect(found[1]).toEqual(found[0]);
  });

  it.each(rows.flatMap(([endpoint, way]) => (way.how === 'itself' ? [[endpoint, way.in]] : [])))(
    '%s, by itself',
    async (endpoint, situation) => {
      const found: string[][] = [];
      for (const address of [PAGE, PANEL]) {
        await open(address, situation);
        found.push(askedFor(endpoint));
      }
      expect(found[0]?.length).toBeGreaterThan(0);
      expect(found[1]).toEqual(found[0]);
    },
  );

  it.each(
    rows.flatMap(([endpoint, way]) => (way.how === 'longer' ? [[endpoint, way] as const] : [])),
  )('%s, on a page of its own', async (_, { in: situation, link, to }) => {
    const found = [];
    for (const address of [PAGE, PANEL]) {
      await open(address, situation);
      found.push(seen('a', link)?.getAttribute('href'));
    }
    expect(found).toEqual([to, to]);
  });
});

describe('a refusal has the same words', () => {
  const sessions = () => asked.filter(({ what }) => what === 'GET session').length;
  const alerts = () =>
    [...document.querySelectorAll('[role=alert]')]
      .filter(isSeen)
      .map((one) => one.textContent)
      .filter(Boolean);

  it.each([
    ...pressed.flatMap(([endpoint, way]) =>
      (
        [
          [401, 'not-signed-in'],
          [403, 'practice-suspended'],
          [404, 'not-found'],
        ] as const
      ).map(([status, code]) => [endpoint, status, code, way] as const),
    ),
    ...pressed.flatMap(([endpoint, way]) =>
      /send$|send-again|undo/.test(endpoint)
        ? (
            ['request-changed', 'address-changed', 'names-not-confirmed', 'request-sent'] as const
          ).map((code) => [endpoint, 409, code, way] as const)
        : [],
    ),
  ])('%s: %i %s', async (endpoint, status, code, way) => {
    const found = [];
    for (const address of [PAGE, PANEL]) {
      await open(address, way.in, undefined, way.also);
      answers[addressOf(endpoint)] = problem(status, code);
      const before = sessions();
      await way.press();
      found.push({ says: alerts(), asksWhoIsThere: sessions() - before });
    }
    expect(found[1]).toEqual(found[0]);
    expect((found[0]?.says.length ?? 0) + (found[0]?.asksWhoIsThere ?? 0)).toBeGreaterThan(0);
  });
});

const controls = (inside: string) => {
  const all = [
    ...(document
      .querySelector(inside)
      ?.querySelectorAll<HTMLElement>('button, a[href], summary, input, select, textarea') ?? []),
  ];
  return all.filter(isSeen).map((one) => {
    const name =
      one instanceof HTMLInputElement ||
      one instanceof HTMLSelectElement ||
      one instanceof HTMLTextAreaElement
        ? one.labels?.[0]?.textContent
        : one.textContent;
    return `${one.localName} ${name?.trim() ?? ''} ${one.getAttribute('href') ?? ''}`.trim();
  });
};

describe('everything that can be pressed or filled in', () => {
  /** The only ones that one of the two has and the other doesn't. */
  const ONLY_THERE = [
    'a Needs you /needs-you',
    'a Map /map/one',
    'a All requests /requests',
    'a Back to Home /',
  ];
  const onlyHere = (now: Situation) => [
    ...['button Close', 'a Open its own page /requests/one'],
    now === 'fromWebsite'
      ? 'a All open Requests to Old Wharf Clinic /map/old-practice/pack_typed'
      : 'a All open Requests to Harbour Medical /map/old-practice/harbour',
  ];

  it.each(
    (Object.keys(SITUATIONS) as Situation[]).flatMap((now) =>
      (['PRACTICE_ADMIN', 'STAFF'] as const).map((role) => [now, role] as const),
    ),
  )('is the same when it is %s, for %s', async (now, role) => {
    const isToCheck = () => document.body.textContent.includes(words.requests.fromWebsite);
    await open(PAGE, now, role);
    const onPage = controls('main');
    expect(isToCheck()).toBe(now === 'fromWebsite');
    await open(PANEL, now, role);
    const inPanel = controls('[data-panel]');
    expect(isToCheck()).toBe(now === 'fromWebsite');
    for (const all of [onPage, inPanel]) {
      expect(all.includes(`button ${words.viewed.show}`)).toBe(role === 'PRACTICE_ADMIN');
    }
    expect(onPage.slice(-4)).toEqual(ONLY_THERE);
    expect(inPanel.slice(0, 3)).toEqual(onlyHere(now));
    expect(inPanel.slice(3)).toEqual(onPage.slice(0, -4));
    expect(onPage.length).toBeGreaterThan(5);
  });
});

describe('while names are hidden', () => {
  const text = () =>
    [document.body, ...document.querySelectorAll('[aria-label], [title]')]
      .flatMap((one) => [
        one.textContent,
        one.getAttribute('aria-label'),
        one.getAttribute('title'),
      ])
      .concat(
        [...document.querySelectorAll('input, textarea, select')].map(
          (one) => (one as HTMLInputElement).value,
        ),
      )
      .join('\n') + document.title;

  it.each(pressed)('%s is offered, at once or after "Show details"', async (endpoint, way) => {
    localStorage.setItem('hide-names', 'yes');
    await open(PANEL, way.in, undefined, way.also);
    expect(text()).not.toMatch(WORDS_ABOUT_PATIENT);
    answers[addressOf(endpoint)] = problem(404, 'not-found');
    if (way.isShort) {
      await way.press();
      expect(askedFor(endpoint)).toHaveLength(1);
      // Neither what it asks before, nor that it failed, nor that it went well.
      expect(text()).not.toMatch(WORDS_ABOUT_PATIENT);
      await open(PANEL, way.in, undefined, way.also);
      answers[addressOf(endpoint)] = answerTo(way);
      await way.press();
      expect(askedFor(endpoint)).toHaveLength(1);
      expect(text()).not.toMatch(WORDS_ABOUT_PATIENT);
    } else {
      await expect(way.press()).rejects.toThrow('There is no');
      await press(words.map.panel.details);
      await way.press();
      expect(askedFor(endpoint)).toHaveLength(1);
    }
  });

  it.each(Object.keys(SITUATIONS) as Situation[])('nothing says who it is when %s', async (now) => {
    localStorage.setItem('hide-names', 'yes');
    await open(PANEL, now);
    expect(document.querySelector('[data-panel] h2')?.textContent).toBe('7KQ-4TX');
    expect(text()).not.toMatch(WORDS_ABOUT_PATIENT);
    await press(words.map.panel.details);
    expect(text()).toContain(requestIn(now).patient);
    expect(text()).toContain(longDate(requestIn(now).dateOfBirth, 'en-AU'));
  });

  const TO_FORM = 'a Open the form of this Request /prepare/pack';
  const SHOW = 'button Show details';
  const AGAIN = 'button Call again on another day';
  const URGENT = 'input Mark it as urgent';
  const CORRECTED = 'a Prepare a corrected form /prepare/pack/corrected';
  const DEVICES = ['button Practice tablet', 'button Personal phone'];
  const ENDS = [
    'button Withdraw it, because the patient changed their mind',
    'button Close it for another reason',
  ];
  /** Everything that somebody can do there without seeing whose it is. */
  const WITHOUT_NAMES: Record<Situation, string[]> = {
    toSign: [TO_FORM, ...DEVICES, ...ENDS],
    fromWebsite: [TO_FORM],
    toSend: [TO_FORM, URGENT, 'button Send the Request', CORRECTED, ...ENDS],
    notChecked: [
      ...[TO_FORM, 'button Go to the check of the patient', 'button Go to the check of who signed'],
      ...[CORRECTED, ...ENDS],
    ],
    leaving: [TO_FORM, 'button Undo', CORRECTED, ...ENDS],
    sent: [TO_FORM, ...ENDS],
    pausable: [TO_FORM, 'button Pause reminders', ...ENDS],
    paused: [TO_FORM, SHOW, 'button Change', 'button End the pause', ...ENDS],
    locked: [AGAIN, TO_FORM, 'button Unlock the link', ...ENDS],
    extendable: [TO_FORM, 'button Extend until 22 March 2027', ...ENDS],
    asksForHelp: [AGAIN, TO_FORM, SHOW, 'button Resume', ...ENDS],
    refused: [AGAIN, TO_FORM, SHOW, 'a Ask another Old Practice /prepare/pack/another', ...ENDS],
    tellSigner: [SHOW, 'button Done, I told them', AGAIN, TO_FORM, ...ENDS],
    toSendAgain: [AGAIN, TO_FORM, URGENT, 'button Send the Request again', ...ENDS],
    arriving: [TO_FORM, ...ENDS],
    arrived: [TO_FORM],
    toConfirm: [TO_FORM],
    roundWaits: [`button ${ASK_RIGHT}`, TO_FORM],
    notCollected: [AGAIN, TO_FORM, ...ENDS],
    toAskForMore: [TO_FORM],
    canBeAdded: [TO_FORM],
    twice: [
      ...['a See both Requests /prepare/pack', TO_FORM],
      'input I have seen both names. Send it to Harbour Medical, Nowra.',
      ...[URGENT, 'button Send the Request', CORRECTED, ...ENDS],
    ],
    finished: [TO_FORM],
    reopenable: ['button Open it again', TO_FORM],
    signatureTooOld: ['a Prepare a new Request /prepare/pack/another', TO_FORM],
    complete: [TO_FORM],
    rejected: ['a Correct the details /prepare/pack', TO_FORM, ...DEVICES, ...ENDS],
    merged: [TO_FORM, ...DEVICES, ...ENDS],
    onHold: [TO_FORM, SHOW, 'button Resume', ...ENDS],
    linkEnded: [TO_FORM, SHOW, 'a Prepare a new Request /prepare/pack/another', ...ENDS],
    child: [TO_FORM, ...DEVICES, ...ENDS],
    signedOnPaper: [TO_FORM, URGENT, 'button Send the Request', CORRECTED, ...ENDS],
    withOthers: [TO_FORM, ...DEVICES, ...ENDS],
  };

  it.each(Object.entries(WITHOUT_NAMES))('is still possible when it is %s', async (now, all) => {
    localStorage.setItem('hide-names', 'yes');
    await open(PANEL, now as Situation);
    expect(controls('[data-panel]').slice(3)).toEqual([SHOW, ...all]);
  });
});
