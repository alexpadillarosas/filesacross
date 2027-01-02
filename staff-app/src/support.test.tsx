import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { readFileSync } from 'node:fs';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { nameOfPalette } from './api/palette';
import { App } from './App';
import './i18n';
import words from './i18n/en-AU.json';
import { PRIMEREACT } from './shared/primereact';

/** The Super Admin finds out why a Request is stuck (Story 6.4). */

const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const REQUEST = '0190c1a0-0000-7000-8000-000000000011';
const OTHER = '0190c1a0-0000-7000-8000-000000000012';
const AT = '2026-12-24T01:00:00Z';
const PATIENT = 'Zoe <b>Invented</b>';
const OPENING = `POST support/requests/${REQUEST}/openings`;

const problem = (status: number, code: string) => () =>
  Response.json(
    { type: 'about:blank', status, code },
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
const hidden = problem(404, 'not-found');
const unreachable = () => Promise.reject(new TypeError('failed'));
const OURS = nameOfPalette(LAVENDER);
const session = (more: object) => () =>
  Response.json({
    ...{ role: 'SUPER_ADMIN', state: 'SIGNED_IN', email: 'robin.invented@clinic.example' },
    ...{ helpEnded: false, mode: 'SYSTEM', modeVersion: 0 },
    ...{ palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, timeZone: 'Australia/Perth' },
    ...more,
  });

const request = (more: object = {}) => ({
  ...{ id: REQUEST, reference: 'QQQ-QQQ', newPractice: 'Invented Harbour Practice' },
  ...{ oldPractice: 'Invented Old Rooms', status: 'SENT', since: AT, madeAt: AT, sentAt: AT },
  ...more,
});
const opened = (more: object = {}) => ({
  ...{ asOf: AT, request: request(), patientName: PATIENT, dateOfBirth: '1961-04-23' },
  ...{
    suspended: false,
    emails: [],
    moreEmails: false,
    files: [],
    moreFiles: false,
    history: [],
    moreHistory: false,
    notShown: 0,
  },
  ...more,
});
const entry = (id: number, event: string, more: object = {}) => ({
  ...{ id: `0190c1a0-0000-7000-8000-0000000009${String(id).padStart(2, '0')}`, event },
  ...{ at: AT, by: 'STAFF', ...more },
});

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
let answers: Record<string, () => Response | Promise<Response>>;
let asked: { what: string; body: unknown }[];

const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));
async function press(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
  await pass(0);
}
async function follow(name: string | RegExp) {
  fireEvent.click(screen.getByRole('link', { name }));
  await pass(0);
}
const stored = () =>
  [localStorage, sessionStorage]
    .flatMap((one) => Object.entries(one as unknown as Record<string, string>))
    .join();
const title = () => screen.getByRole('heading', { level: 1 });
const text = () => document.body.textContent;
const times = (what: string) => asked.filter((one) => one.what === what).length;
const alerts = () =>
  screen
    .getAllByRole('alert')
    .map((one) => one.textContent)
    .filter(Boolean);
async function open(address: string, state: unknown = null) {
  window.history.replaceState(state, '', address);
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': session({}),
    'GET status': () => Response.json({ status: 'running' }),
    'GET practices': () =>
      Response.json({
        practices: [
          {
            ...{ id: PRACTICE, name: 'Invented Harbour Practice', abn: '47999999901' },
            ...{ check: 'CHECKED', checks: [], changedSinceCheck: false, switchedOn: [] },
          },
        ],
      }),
    'GET support/problems': () => Response.json({ problems: [], more: false }),
    'GET support/openings': () => Response.json({ openings: [], more: false }),
    'POST support/search': () => Response.json({ requests: [request()], more: false }),
    [OPENING]: () => Response.json(opened()),
  };
  server.mockImplementation(async (one) => {
    const what = `${one.method} ${one.url.replace(/^.*\/api\/staff\//, '')}`;
    const body = await one.text();
    asked.push({ what, body: body ? JSON.parse(body) : undefined });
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

describe('the search', () => {
  it('is reached from Home', async () => {
    await open('/');
    await follow('Support');
    expect(title().textContent).toBe('Support');
    expect(document.activeElement).toBe(title());
  });

  it.each(['STAFF', 'PRACTICE_ADMIN'])('is not there for %s', async (role) => {
    answers['GET session'] = session({ role });
    for (const address of ['', '/problems', '/log', `/requests/${REQUEST}`]) {
      await open(`/support${address}`);
      expect(title().textContent).toBe('Home');
      expect(screen.queryByRole('link', { name: 'Support' })).toBeNull();
      cleanup();
    }
    expect(asked.filter(({ what }) => what.includes('support'))).toEqual([]);
  });

  it('finds a Reference, which is in no address, and names no patient', async () => {
    await open('/support');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: ' qqq qqq ' } });
    await press('Find');
    expect(asked.at(-1)).toEqual({ what: 'POST support/search', body: { reference: 'qqq qqq' } });
    const row = screen.getByRole('listitem');
    expect(row.textContent).toMatch(
      /QQQ-QQQ.*Invented Harbour Practice.*Invented Old Rooms.*Sent.*24 December 2026.*9:00.am/,
    );
    expect(screen.getAllByRole('status').map((one) => one.textContent)).toContain('1 Request');
    expect(window.location.href).not.toMatch(/qqq/i);
    expect(stored()).not.toMatch(/qqq/i);
  });

  it('finds a practice, and goes on with older ones at the first new one', async () => {
    answers['POST support/search'] = () => Response.json({ requests: [request()], more: true });
    await open('/support');
    fireEvent.change(screen.getByLabelText('Practice'), { target: { value: PRACTICE } });
    await press('Find');
    expect(asked.at(-1)?.body).toEqual({ practice: PRACTICE });
    expect(text()).toContain('There are older ones.');

    answers['POST support/search'] = () =>
      Response.json({ requests: [request({ id: OTHER, reference: 'RRR-RRR' })], more: false });
    await press('Show older ones');
    expect(asked.at(-1)?.body).toEqual({ practice: PRACTICE, before: REQUEST, beforeMadeAt: AT });
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(document.activeElement).toBe(document.getElementById(OTHER));
    expect(screen.queryByRole('button', { name: 'Show older ones' })).toBeNull();
  });

  it('takes either a Reference or a practice', async () => {
    await open('/support');
    await press('Find');
    expect(text()).toContain('Type a Reference or choose a practice first.');
    expect(document.activeElement).toBe(screen.getByLabelText('Reference'));
    expect(times('POST support/search')).toBe(0);
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'QQQ' } });
    fireEvent.change(screen.getByLabelText('Practice'), { target: { value: PRACTICE } });
    expect(screen.getByLabelText<HTMLInputElement>('Reference').value).toBe('');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'QQQ' } });
    expect(screen.getByLabelText<HTMLSelectElement>('Practice').value).toBe('');
  });

  it('says when nothing fits, when nobody answers, and what is not known', async () => {
    answers['POST support/search'] = () => Response.json({ requests: [], more: false });
    await open('/support');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'x' } });
    await press('Find');
    expect(text()).toContain('No Request fits. Check the Reference with the practice.');

    answers['POST support/search'] = unreachable;
    await press('Find');
    expect(alerts()).toEqual(["This can't be shown, because the server didn't answer."]);
    expect(text()).not.toContain('No Request fits.');

    answers['POST support/search'] = () =>
      Response.json({
        requests: [{ id: REQUEST, reference: 'QQQ-QQQ', newPractice: 'A', since: AT, madeAt: AT }],
        more: false,
      });
    await press('Find');
    expect(alerts()).toEqual([]);
    expect(screen.getByRole('listitem').textContent).toMatch(
      /Not chosen yet.*Another status.*Not sent yet/,
    );
  });

  it('works for a Reference while the practices do not load', async () => {
    answers['GET practices'] = unreachable;
    await open('/support');
    expect(alerts()).toEqual([
      "The practices can't be listed, because the server didn't answer. You can still search for a Reference.",
    ]);
    answers['GET practices'] = () => Response.json({ practices: [] });
    await press('Try again');
    expect(screen.getByLabelText('Practice')).toBeTruthy();
  });

  it('says how many have a problem', async () => {
    const one = { ...request(), request: REQUEST, problem: 'SCAN_LATE' };
    answers['GET support/problems'] = () => Response.json({ problems: [one, one], more: false });
    await open('/support');
    expect(screen.getByRole('link', { name: 'Problems (2)' })).toBeTruthy();
    cleanup();
    answers['GET support/problems'] = () => Response.json({ problems: [one], more: true });
    await open('/support');
    expect(screen.getByRole('link', { name: 'Problems (more than 1)' })).toBeTruthy();
    cleanup();
    answers['GET support/problems'] = unreachable;
    await open('/support');
    expect(screen.getByRole('link', { name: 'Problems' })).toBeTruthy();
  });

  it('asks once, and not for ever, when the server does not know the address', async () => {
    answers['GET support/problems'] = hidden;
    answers['GET support/openings'] = hidden;
    for (const [address, what] of [
      ['/support', 'GET support/problems'],
      ['/support/problems', 'GET support/problems'],
      ['/support/log', 'GET support/openings'],
    ] as const) {
      asked = [];
      await open(address);
      await pass(20_000);
      expect(times(what)).toBe(1);
      cleanup();
    }
  });

  it('keeps what was found when one of them is gone', async () => {
    answers[OPENING] = hidden;
    await open('/support');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'QQQ-QQQ' } });
    await press('Find');
    await follow('QQQ-QQQ');
    await press('Open the Request');
    expect(alerts()[0]).toMatch(/^There is no such Request any more\./);
    await follow('Back to Support');
    expect(screen.getByRole('link', { name: 'QQQ-QQQ' })).toBeTruthy();
  });

  it('asks who is signed in when the address is suddenly hidden', async () => {
    await open('/support');
    answers['POST support/search'] = hidden;
    answers['GET session'] = problem(401, 'not-signed-in');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'x' } });
    await press('Find');
    expect(title().textContent).toBe('Sign in');
  });
});

describe('one Request', () => {
  it('asks first, and opens once with each press', async () => {
    await open('/support');
    fireEvent.change(screen.getByLabelText('Reference'), { target: { value: 'QQQ-QQQ' } });
    await press('Find');
    await follow('QQQ-QQQ');
    expect(title().textContent).toBe('Open Request QQQ-QQQ?');
    expect(text()).toContain(
      "This is written in the support log, with the time and that it was you. The practice doesn't see it.",
    );
    expect(times(OPENING)).toBe(0);

    await press('Open the Request');
    expect(times(OPENING)).toBe(1);
    expect(title().textContent).toBe('Request QQQ-QQQ');
    expect(document.activeElement).toBe(title());
    // A name is text, whatever it holds.
    expect(text()).toContain(PATIENT);
    expect(document.querySelector('b')).toBeNull();
    expect(text()).toContain('23 April 1961');
    expect(text()).toContain("You can't change anything here. Tell the practice what to do.");
    expect(stored()).not.toMatch(/Zoe|QQQ/);
    expect(JSON.stringify(window.history.state)).not.toContain('Zoe');

    // What was found is still there, and "Back" asks again.
    await follow('Back to Support');
    expect(screen.getByRole('link', { name: 'QQQ-QQQ' })).toBeTruthy();
    expect(text()).not.toContain('Zoe');
    await follow('QQQ-QQQ');
    expect(title().textContent).toBe('Open Request QQQ-QQQ?');
    expect(times(OPENING)).toBe(1);
  });

  it('opens nothing by its address alone', async () => {
    await open(`/support/requests/${REQUEST}`);
    expect(title().textContent).toBe('Open this Request?');
    await pass(120_000);
    expect(times(OPENING)).toBe(0);
  });

  it('has nothing to press or to follow but the way back', async () => {
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    expect(screen.getAllByRole('button').map((one) => one.textContent)).toEqual(['Open again']);
    expect(screen.queryAllByRole('textbox')).toEqual([]);
    expect(screen.getAllByRole('link').map((one) => one.textContent)).toEqual(['Back to Support']);
  });

  it('asks again before it opens the same one again', async () => {
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    await press('Open again');
    expect(title().textContent).toBe('Open this Request?');
    expect(document.activeElement).toBe(title());
    expect(text()).not.toContain('Zoe');
    expect(times(OPENING)).toBe(1);
  });

  it('opens only once while it waits', async () => {
    let load: (response: Response) => void = () => undefined;
    answers[OPENING] = () => new Promise<Response>((resolve) => (load = resolve));
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    await press('Opening');
    expect(times(OPENING)).toBe(1);
    load(Response.json(opened()));
    await pass(0);
    expect(title().textContent).toBe('Request QQQ-QQQ');
  });

  it('says when it is not there or nobody answered', async () => {
    answers[OPENING] = unreachable;
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    expect(alerts()[0]).toMatch(/^This can't be shown, because the server didn't answer\./);
    answers[OPENING] = hidden;
    await press('Open the Request');
    expect(alerts()[0]).toMatch(/^There is no such Request any more\./);
    expect(title().textContent).toBe('Open this Request?');
    // It says so as long as somebody looks at it.
    await pass(5000);
    expect(alerts()[0]).toMatch(/^There is no such Request any more\./);
    answers['GET session'] = problem(401, 'not-signed-in');
    await press('Open the Request');
    expect(title().textContent).toBe('Sign in');
  });

  it('says what is there, and what is empty', async () => {
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    for (const words of ['No emails are here now.', 'No files are here now.', 'Nothing yet.']) {
      expect(text()).toContain(words);
    }
    expect(text()).not.toContain('This practice is suspended');
    cleanup();
    answers[OPENING] = () =>
      Response.json(
        opened({
          ...{ suspended: true, closedReason: 'EXPIRED', notSent: 'OUR_FAULT' },
          ...{ signBy: AT, sendBy: AT, deleteAt: AT, moreHistory: true, notShown: 1 },
          emails: [
            { email: 'REQUEST', madeAt: AT, state: 'NO_MAILBOX' },
            { email: 'NEVER_KNOWN', madeAt: AT },
            { madeAt: AT, state: 'SENT' },
          ],
          ...{ moreEmails: true, moreFiles: true },
          files: [
            { round: 1, number: 2, state: 'PASSED', since: AT, size: 2048 },
            { round: 3, state: 'REFUSED', since: AT, size: 10, why: 'VIRUS' },
            { round: 3, state: 'CLEARED', size: 10 },
            { state: 'NEVER_KNOWN', since: AT, size: 10 },
            { number: 4, state: 'PASSED', since: AT, size: 10 },
          ],
          history: [
            entry(1, 'REQUEST_STATUS_CHANGED', { from: 'SENT', to: 'OPENED', by: 'VISITOR' }),
            entry(2, 'REQUEST_STATUS_CHANGED', { to: 'CLOSED', closedReason: 'EXPIRED' }),
            entry(3, 'FILES_RECEIVED', { files: 3, leftOut: 1, round: 2, by: 'ITSELF' }),
            entry(4, 'RECEIVED_FILES_CONFIRMED', { files: 2, blocked: 1 }),
            entry(5, 'REMINDER_MADE', { reminder: 2, by: 'FILESACROSS' }),
            entry(6, 'FILE_DOWNLOADED', { file: 7 }),
            entry(7, 'LINK_EXTENDED', { dayBefore: '2027-01-01', dayAfter: '2027-01-08' }),
            entry(8, 'BROWSER_REMEMBERED', { days: 30 }),
            entry(9, 'LINK_WRONG_CODES', { wrongTries: 5 }),
            entry(10, 'NEVER_KNOWN', { by: undefined }),
          ],
        }),
      );
    await open(`/support/requests/${REQUEST}`);
    await press('Open the Request');
    const rowsOf = (name: string) => {
      const part = screen.getByRole('heading', { level: 2, name }).closest('section');
      return within(part ?? document.body)
        .getAllByRole('listitem')
        .map((one) => [...one.children].map((line) => line.textContent).join(' | '));
    };
    const moment = /24 December 2026.*9:00.am/;
    expect(text()).toContain(
      'This practice is suspended. Its emails wait, and no Request is sent.',
    );
    expect(text()).toContain('The link for the Old Practice expired');
    expect(text()).toContain('FilesAcross had a fault. The practice can send it again.');
    expect(text()).toContain("1 entry isn't shown, because a newer version wrote it.");
    expect(text()).toContain('Only the newest 10 entries are shown.');
    expect(text()).toContain('Only the newest 3 are shown. There are more.');
    expect(text()).toContain('Only the newest 5 are shown. There are more.');
    expect(text()).toContain('Times are those of this computer, ');
    expect(rowsOf('Emails')[0]).toMatch(moment);
    expect(rowsOf('Emails').map((one) => one.split(' | ').slice(0, 2))).toEqual([
      ['Request to an Old Practice', "Returned, because this mailbox doesn't exist"],
      ['Another email', 'Another state'],
      ['Another email', 'Sent, no delivery report yet'],
    ]);
    expect(rowsOf('Files').map((one) => one.replace(/, since [^|]*/, ' '))).toEqual([
      'File 2, round 1 | Ready to download | 2 KB',
      'A file, round 3 | Not accepted | It has a virus. | 1 KB',
      'A file, round 3 | Checked | 1 KB',
      'Scan of a form on paper | Another state | 1 KB',
      'File 4, scan of a form on paper | Ready to download | 1 KB',
    ]);
    expect(rowsOf('What happened').map((one) => one.split(' | ').slice(0, -1).join(' | '))).toEqual(
      [
        'The status was changed. | From "Sent" to "Opened".',
        'The status was changed. | Now: "Closed". The link for the Old Practice expired.',
        'The practice received the files. | 3 files. 1 file was left out. Round 2.',
        'The practice confirmed the files. Every copy in FilesAcross is deleted. | 2 files. 1 of them was locked because of a virus.',
        'The Old Practice is reminded by email. | Reminder 2.',
        'A file was downloaded. | File 7.',
        'The link of the Old Practice was extended. | New date: 8 January 2027. Date before: 1 January 2027.',
        'A browser of the Old Practice was remembered. For a while, it opens this Request without a code. | For 30 days.',
        'Several wrong codes were typed for the Request within a day. The link still worked then. After too many, it is locked. | 5 wrong tries.',
        'Something changed.',
      ],
    );
    expect(rowsOf('What happened').map((one) => one.split(', ').at(-1))).toEqual([
      'signer or Old Practice',
      'Staff',
      'by itself',
      'Staff',
      'FilesAcross',
      ...Array<string>(4).fill('Staff'),
      'somebody',
    ]);
    // Never a code of ours.
    expect(text()).not.toMatch(/[A-Z]+_[A-Z]+/);
  });
});

describe('the problems', () => {
  it('are listed with what to do, and lead to the page that asks', async () => {
    answers['GET support/problems'] = () =>
      Response.json({
        more: true,
        problems: [
          ...Object.keys(words.support.problem).map((name) => ({
            ...{ request: REQUEST, reference: 'QQQ-QQQ', newPractice: 'Invented Harbour' },
            ...{ oldPractice: 'Invented Old Rooms', problem: name, since: AT },
          })),
          {
            ...{ request: OTHER, reference: 'RRR-RRR', newPractice: 'Invented Hill' },
            ...{ problem: 'NEVER_KNOWN', since: AT },
          },
        ],
      });
    await open('/support/problems');
    expect(title().textContent).toBe('Requests with problems');
    const rows = screen.getAllByRole('listitem').map((one) => one.textContent);
    expect(rows).toHaveLength(8);
    for (const [place, sentence] of Object.values(words.support.problem).entries()) {
      expect(rows[place]).toContain(sentence);
    }
    expect(rows.filter((one) => one.includes('The email was written on'))).toHaveLength(2);
    expect(rows[7]).toMatch(/Something else is stuck.*Not chosen yet/);
    expect(text()).toContain('Only the oldest 8 are shown. There are more.');
    await follow('RRR-RRR');
    expect(title().textContent).toBe('Open Request RRR-RRR?');
  });

  it('say when there are none, and when nobody answers', async () => {
    answers['GET support/problems'] = unreachable;
    await open('/support/problems');
    expect(alerts()).toEqual(["This can't be shown, because the server didn't answer."]);
    answers['GET support/problems'] = () => Response.json({ problems: [], more: false });
    await press('Try again');
    expect(text()).toContain('No problem was found.');
  });
});

describe('the log', () => {
  const opening = (id: string, more: object = {}) => ({
    ...{ id, at: AT, by: 'Robin Invented', practice: 'Invented Harbour', reference: 'QQQ-QQQ' },
    ...more,
  });

  it('says who opened what, and goes on with older ones', async () => {
    answers['GET support/openings'] = () =>
      Response.json({
        openings: [opening(REQUEST), { id: OTHER, at: AT, byRemoved: true }],
        more: true,
      });
    await open('/support/log');
    expect(title().textContent).toBe('Support log');
    const rows = () => screen.getAllByRole('listitem').map((one) => one.textContent);
    expect(rows()[0]).toMatch(/9:00.amQQQ-QQQInvented HarbourOpened by Robin Invented$/);
    expect(rows()[1]).toMatch(/Deleted sinceOpened by somebody who was removed$/);

    answers[`GET support/openings?before=${OTHER}`] = unreachable;
    await press('Show older ones');
    expect(alerts()).toEqual(["This can't be shown, because the server didn't answer."]);
    answers[`GET support/openings?before=${OTHER}`] = () =>
      Response.json({ openings: [opening(PRACTICE)], more: false });
    await press('Show older ones');
    expect(rows()).toHaveLength(3);
    expect(document.activeElement).toBe(document.getElementById(PRACTICE));
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('says when it is empty', async () => {
    await open('/support/log');
    expect(text()).toContain('Nobody has opened a Request here yet.');
  });
});

describe('the words', () => {
  interface Schema {
    enum?: string[];
  }
  const { components } = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as {
    components: { schemas: Record<string, Schema | undefined> };
  };

  /** A new one in the server needs words here. */
  it.each([
    ['SupportEmail', words.support.emailName],
    ['EmailState', words.support.email],
    ['SupportFileState', words.support.state],
    ['SupportRefusal', words.support.why],
    ['ClosedReason', words.support.closed],
    ['NotSent', words.support.notSent],
    ['EndReason', words.support.ended],
    ['ReturnedWhy', words.support.returned],
    ['FormEmailProblem', words.support.emailProblem],
    ['SupportProblem', words.support.problem],
    ['SupportBy', words.support.by],
  ])('name every %s', (name, texts) => {
    expect(Object.keys(texts).toSorted()).toEqual(components.schemas[name]?.enum?.toSorted());
  });

  it('name every kind of entry but the one that the server hides', () => {
    expect([...Object.keys(words.support.event), 'NOTE_DELETED'].toSorted()).toEqual(
      components.schemas.RequestEvent?.enum?.toSorted(),
    );
  });
});
