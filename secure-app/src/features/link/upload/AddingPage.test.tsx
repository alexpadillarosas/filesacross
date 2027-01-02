import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { asServer } from '../../../../../config/asServer';
import visitorApi from '../../../../../server/openapi/visitor.json';
import { App } from '../../../App';
import '../../../i18n';

const LINK = '0190c1a0-0000-7000-8000-000000000001';
const RED_GUM = { name: 'Red Gum Clinic', phone: '(02) 5550 1234' };
const MB = 1024 * 1024;
const problem = (status: number, code: string) =>
  Response.json({ type: 'about:blank', status, code }, { status });
// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const file = (name: string, state: string) => ({
  ...{ id: crypto.randomUUID(), name, size: 2 * MB, modified: 1, partSize: 8 * MB },
  ...{ state, begun: [], late: false },
});
const SENT = { name: 'history.pdf', size: 9 * MB, at: '2027-01-11T03:30:00Z' };
const MISSING = { name: 'letters.pdf', size: 3 * MB, why: 'PASSWORD' };

let files: ReturnType<typeof file>[];
let refused: unknown[];
let sent: { at: string; name: string; kind: string } | undefined;
let adding: Record<string, unknown> | undefined;
let timeOver: boolean;
let state: string;
let isAsking: boolean;
/** Whether the link has ended, and what the practice got with it. */
let ended: { files: string[]; leftOut: string[]; ending: string } | undefined;
let bodies: { what: string; body: Record<string, unknown> }[];
let send: () => Response;

const list = () =>
  Response.json({
    ...{ open: !sent && !timeOver, timeOver, files, refused },
    limits: { size: 20, files: 3, endings: ['pdf', 'jpg'], partSize: 8 * MB, unsentHours: 24 },
    ...(sent && { sent }),
    ...(adding && { adding }),
  });

/** One file of this record arrived, and one is missing. */
function arrived(...missing: object[]) {
  files = [];
  refused = [];
  sent = undefined;
  state = 'FOR_MISSING_FILE';
  adding = {
    ...{ until: '2027-01-18', sent: [SENT], missing },
    ...{ patientName: 'Zoë Nguyễn', patientBirthDate: '1961-04-03' },
  };
}

function answer(what: string, body: Record<string, unknown>) {
  if (ended && what !== 'released') {
    return problem(401, 'not-signed-in');
  }
  switch (what) {
    case 'request':
      return adding
        ? problem(401, 'not-signed-in')
        : Response.json({
            ...{ reference: '7KQ-4TX', urgent: false, practice: RED_GUM, usbRefused: false },
            patient: { name: 'Zoë Nguyễn', dateOfBirth: '1961-04-03', phone: '0491 570 006' },
            formState: 'READY',
            form: { oldPractice: 'Possum Rooms', lines: [], printable: true },
            ...{ answers: [], uploads: true },
          });
    case 'files':
      return list();
    case 'send':
      sent = { at: '2027-01-13T01:00:00Z', name: String(body.name), kind: 'FULL' };
      return send();
    case 'released':
      return Response.json({ released: ended !== undefined, files: [], leftOut: [], ...ended });
    case 'active':
      return Response.json({ secondsLeft: 3600, secondsUntilWarning: 3540 });
    default:
      throw new Error(`Not expected: ${what}`);
  }
}

const text = () => document.body.textContent;
const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
async function says(words: string) {
  for (let i = 0; !text().includes(words); i++) {
    if (i > 200) {
      throw new Error(`"${words}" isn't in: ${text()}`);
    }
    await act(() => new Promise((next) => setImmediate(next)));
    await pass(0);
  }
}
/** The page asks by itself, in its own time. */
const saysLater = async (words: string) => {
  for (let i = 0; i < 20 && !text().includes(words); i++) {
    await pass(30_000);
  }
  await says(words);
};
const title = () => screen.getByRole('heading', { level: 1 }).textContent;
const button = (name: string) => screen.getByRole('button', { name });
async function press(name: string) {
  button(name).focus();
  fireEvent.click(button(name));
  await pass(0);
}
const typeName = () =>
  fireEvent.change(screen.getByRole('textbox', { name: 'Your name' }), {
    target: { value: 'Robin Invented' },
  });
async function open(words: string) {
  window.history.replaceState(null, '', '/upload#invented-token_1');
  render(
    <StrictMode>
      <App />
    </StrictMode>,
  );
  await says(words);
}

beforeEach(() => {
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date', 'performance'],
  });
  files = [];
  refused = [];
  sent = undefined;
  adding = undefined;
  timeOver = false;
  state = 'WORKS';
  isAsking = false;
  ended = undefined;
  bodies = [];
  send = list;
  server.mockImplementation(async (request) => {
    const what = request.url.replace(/^.*\/api\/visitor\/(links\/[\w-]{36}\/)?/, '');
    const body = JSON.parse((await request.text()) || '{}') as Record<string, unknown>;
    bodies.push({ what, body });
    if (what === 'links/open') {
      const opened = Response.json({
        ...{ link: LINK, state, practice: RED_GUM, codesSent: 1, codeSent: false },
        ...{ codeOpen: false, rememberDays: 30 },
        ...(!isAsking && { visit: { secondsLeft: 3600, secondsUntilWarning: 3540 } }),
      });
      return asServer(visitorApi, request, opened);
    }
    return what === `links/${LINK}`
      ? Response.json({ secondsLeft: 3600, secondsUntilWarning: 3540 })
      : asServer(visitorApi, request, answer(what, body));
  });
});

afterEach(() => {
  fireEvent(window, new Event('pagehide'));
  cleanup();
  server.mockReset();
  vi.useRealTimers();
});

describe('the link of a record without one of its files', () => {
  it('goes on in the same window, and says until when', async () => {
    files = [file('history.pdf', 'CHECKING')];
    sent = { at: SENT.at, name: 'Robin Invented', kind: 'FULL' };
    refused = [{ id: crypto.randomUUID(), ...MISSING, inner: null, leftOut: true }];
    await open("we're checking them");
    arrived(MISSING);
    await saysLater('You can also do this later.');
    expect(title()).toBe('Sent. No USB, no post office.');
    expect(text()).toContain(
      "You can also do this later. Your link stays open until the end of 18 January 2027, only for adding what's missing.",
    );
    expect(text()).toContain('letters.pdf');
    expect(text()).toContain('history.pdf');
    // Nothing more can happen by itself, so the page stops asking.
    await pass(60_000);
    const asked = bodies.length;
    await pass(1_800_000);
    expect(bodies.slice(asked).filter(({ what }) => what === 'files')).toHaveLength(0);
    // Nothing of the Request is here any more, and nobody is asked twice about a job.
    expect(text()).not.toContain('Possum Rooms');
    await press('Add the missing file');
    expect(title()).toBe("Add the missing file to Zoë Nguyễn's record");
    expect(document.activeElement?.tagName).toBe('H1');
    expect(screen.getByText('Drop the missing file here')).toBeTruthy();
  });

  it('shows what arrived only to read, and asks for a name and no kind', async () => {
    arrived(MISSING, { size: 1, why: 'DAMAGED' });
    await open('The missing files');
    expect(title()).toBe("Add the missing files to Zoë Nguyễn's record");
    expect(text()).toContain("You can see what you sent, but you can't open or change it here.");
    expect(text()).toContain('Your link works until the end of 18 January 2027.');
    expect(text()).toContain(
      'Add everything that is missing before you send. This link closes once the files have arrived, unless one is left out again.',
    );
    expect(screen.getByText('Drop the missing files here')).toBeTruthy();
    expect(text()).toContain('letters.pdf');
    expect(screen.queryByRole('link', { name: /history/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /history/ })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
    expect(bodies.map(({ what }) => what)).not.toContain('request');
    await press('Send missing file');
    expect(text()).toContain('Add the missing files first.');
    expect(bodies.map(({ what }) => what)).not.toContain('send');
  });

  it('sends what is there, and says when nothing is missing any more', async () => {
    arrived(MISSING);
    files = [file('letters again.pdf', 'PASSED')];
    await open('The missing file');
    expect(text()).toContain('Nothing is sent until you press "Send missing file".');
    expect(text()).not.toContain('Add everything that is missing');
    typeName();
    await press('Send missing file');
    await says("we're checking");
    const body = bodies.find(({ what }) => what === 'send')?.body;
    expect(body).toMatchObject({ name: 'Robin Invented', files: [files[0]?.id] });
    expect(body).not.toHaveProperty('kind');
    expect(text()).not.toContain('Full record');
    ended = { files: [files[0]?.id ?? ''], leftOut: [], ending: 'COMPLETE' };
    await saysLater('Missing file sent');
    expect(title()).toBe('Missing file sent');
    expect(text()).toContain('Red Gum Clinic has been told that the record is complete now.');
    expect(screen.queryByRole('button', { name: 'Add the missing file' })).toBeNull();
  });

  it('counts the files on its button', async () => {
    arrived(MISSING);
    files = [file('one.pdf', 'PASSED'), file('two.pdf', 'PASSED')];
    await open('The missing file');
    expect(button('Send 2 missing files')).toBeTruthy();
    expect(text()).toContain('press "Send 2 missing files"');
  });

  it('can be used again when a file is left out again', async () => {
    arrived(MISSING);
    files = [file('one.pdf', 'CHECKING')];
    sent = { at: '2027-01-13T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking");
    const { at } = sent;
    arrived(MISSING, { name: 'two.pdf', size: 1, why: 'DAMAGED' });
    adding = { ...adding, sent: [SENT, { ...SENT, name: 'one.pdf', at }] };
    await saysLater('You can also do this later.');
    expect(title()).toBe('Sent. No USB, no post office.');
    expect(text()).toContain('two.pdf');
    // This page says that the link stays open, so nothing on it says that the link closes.
    expect(text()).not.toMatch(/link (closes|is closed)/);
    await press('Add the missing files');
    expect(title()).toBe("Add the missing files to Zoë Nguyễn's record");
  });

  it('sends another delivery the second time, and not the first one again', async () => {
    const first = file('history.pdf', 'CHECKING');
    files = [first];
    refused = [{ id: crypto.randomUUID(), ...MISSING, inner: null, leftOut: true }];
    await open('Zoë Nguyễn');
    typeName();
    fireEvent.click(screen.getByRole('radio', { name: /^Full record/ }));
    // The answer is lost, so only the list says that it was sent.
    send = () => problem(503, 'not-available');
    await press('Send records');
    await saysLater("we're checking");
    send = list;
    arrived(MISSING);
    // A colleague added it in another window.
    files = [file('letters again.pdf', 'PASSED')];
    await saysLater('You can also do this later.');
    await press('Add the missing file');
    await says('letters again.pdf');
    if (!screen.queryByDisplayValue('Robin Invented')) {
      typeName();
    }
    await press('Send missing file');
    await says("we're checking");
    const [one, two, ...others] = bodies.filter(({ what }) => what === 'send');
    expect(others).toHaveLength(0);
    expect(one?.body).toMatchObject({ files: [first.id] });
    expect(two?.body).toMatchObject({ files: [files[0]?.id] });
    // With the same one, the server would take it for the first and send nothing.
    expect(two?.body.press).toMatch(/^[\w-]{36}$/);
    expect(two?.body.press).not.toBe(one?.body.press);
  });

  it('never says that the record is complete when nobody knows it', async () => {
    arrived(MISSING, { name: 'two.pdf', size: 1, why: 'DAMAGED' });
    files = [file('one.pdf', 'CHECKING')];
    sent = { at: '2027-01-13T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking");
    ended = { files: ['1', '2'], leftOut: [], ending: 'ADDED' };
    await saysLater('Your link is closed now.');
    expect(title()).toBe('Missing files sent');
    expect(text()).toContain(
      'Red Gum Clinic has the files that you added. Your link is closed now. Is something still missing? Phone Red Gum Clinic on (02) 5550 1234.',
    );
    expect(text()).not.toContain('complete');
  });

  it('lists what is missing in the end', async () => {
    arrived(MISSING);
    files = [file('one.pdf', 'CHECKING')];
    sent = { at: '2027-01-13T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking");
    ended = { files: [files[0]?.id ?? ''], leftOut: ['PASSWORD'], ending: 'INCOMPLETE' };
    await saysLater('Sent. No USB, no post office.');
    expect(text()).toContain('letters.pdf');
    expect(text()).not.toContain('complete');
    expect(screen.queryByRole('button', { name: /^Add the missing/ })).toBeNull();
  });

  it('knows from the list that it arrived when the answer to "send" was lost', async () => {
    arrived(MISSING);
    files = [file('one.pdf', 'PASSED')];
    await open('The missing file');
    typeName();
    send = () => {
      // It arrived at once, and one of two was left out.
      arrived(MISSING);
      adding = { ...adding, sent: [SENT, { ...SENT, at: '2027-01-13T01:00:00Z' }] };
      return list();
    };
    await press('Send missing file');
    await says('You can also do this later.');
    expect(title()).toBe('Sent. No USB, no post office.');
    expect(screen.queryByRole('alert')).toBeNull();
    expect(text()).not.toContain('changed');
  });

  it('says first what arrived when another call learns it before the list', async () => {
    files = [file('history.pdf', 'CHECKING')];
    sent = { at: SENT.at, name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking them");
    arrived(MISSING);
    fireEvent(window, new PageTransitionEvent('pageshow', { persisted: true }));
    await saysLater('You can also do this later.');
    expect(title()).toBe('Sent. No USB, no post office.');
  });

  it('notices an arrival although the list of what arrived got shorter', async () => {
    arrived(MISSING);
    adding = { ...adding, sent: [SENT, { ...SENT, name: 'second.pdf' }] };
    files = [file('one.pdf', 'CHECKING')];
    sent = { at: '2027-01-13T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking");
    arrived(MISSING);
    adding = { ...adding, sent: [{ ...SENT, name: 'one.pdf', at: '2027-01-13T01:00:00Z' }] };
    await saysLater('You can also do this later.');
    expect(title()).toBe('Sent. No USB, no post office.');
  });

  it('names the time when its last day is not whole', async () => {
    arrived(MISSING);
    adding = { ...adding, untilAt: '2027-01-18T03:30:00Z' };
    await open('The missing file');
    expect(text()).toMatch(/Your link works until [^.]*18 January[^.]*\./);
    expect(text()).not.toContain('the end of');
  });

  it('works without the name and the date of birth', async () => {
    arrived(MISSING);
    adding = { ...adding, patientName: undefined, patientBirthDate: undefined };
    files = [file('one.pdf', 'PASSED')];
    await open('The missing file');
    expect(title()).toBe("Add the missing file to the patient's record");
    expect(text()).not.toContain('Invalid');
    expect(text()).not.toContain('undefined');
    expect(button('Send missing file')).toBeTruthy();
    typeName();
    await press('Send missing file');
    await says("we're checking");
    ended = { files: [files[0]?.id ?? ''], leftOut: ['PASSWORD'], ending: 'INCOMPLETE' };
    await saysLater('Red Gum Clinic has your files now.');
    expect(text()).toContain('one.pdf');
    expect(text()).toContain('letters.pdf');
  });

  it('says to phone when uploads are switched off', async () => {
    arrived(MISSING);
    const before = server.getMockImplementation();
    server.mockImplementation((request) =>
      request.url.endsWith('/files')
        ? Promise.resolve(problem(404, 'not-found'))
        : (before?.(request) ?? Promise.reject(new Error())),
    );
    await open("Files can't be added now");
    expect(text()).toContain('(02) 5550 1234');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('says to phone when the link is full', async () => {
    arrived(MISSING);
    adding = { ...adding, full: true };
    await open('The missing file');
    expect(text()).toContain(
      'No more files can be added here. Please phone Red Gum Clinic on (02) 5550 1234.',
    );
    expect(screen.queryByText('Drop the missing file here')).toBeNull();
    expect(screen.queryByRole('button', { name: /^Send/ })).toBeNull();
  });

  it('only lets questions be answered once its time is over', async () => {
    arrived(MISSING);
    timeOver = true;
    files = [file('one.pdf', 'CHECKING'), file('two.pdf', 'CHECKING')];
    sent = { at: '2027-01-13T01:00:00Z', name: 'Robin Invented', kind: 'FULL' };
    await open("we're checking");
    expect(title()).toBe("We're checking the missing files");
    expect(text()).not.toContain('Your link works until');
    expect(screen.queryByRole('button', { name: 'Cancel sending' })).toBeNull();
    expect(screen.queryByRole('button', { name: /^Remove/ })).toBeNull();
  });

  it('tells only who had it open that the time to add files is over', async () => {
    state = 'EXPIRED';
    isAsking = true;
    await open('The time to send these records is over.');
    expect(text()).not.toContain('missing');
  });

  it('opens nothing when the list can not be read', async () => {
    arrived(MISSING);
    const before = adding;
    adding = undefined;
    await open('Try again');
    adding = before;
    await press('Try again');
    await says('The missing file');
  });
});
