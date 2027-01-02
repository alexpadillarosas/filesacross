import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { readFileSync } from 'node:fs';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { EmailWording } from './api/emailWords';
import { nameOfPalette } from './api/palette';
import type { SettingName, SettingNow } from './api/settings';
import { App } from './App';
import './i18n';
import words from './i18n/en-AU.json';
import { NOTES } from './features/settings/values';
import { PRIMEREACT } from './shared/primereact';

/** What the Super Admin and the practices change on the screen (Story 6.1). */

const EMAIL = 'robin.invented@clinic.example';
const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const problem =
  (status: number, code: string, more = {}) =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const OURS = nameOfPalette(LAVENDER);
const session = (role: string) => () =>
  Response.json({
    role,
    state: 'SIGNED_IN',
    email: EMAIL,
    ...(role !== 'SUPER_ADMIN' && { practice: PRACTICE, timeZone: 'Australia/Sydney' }),
    ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
  });
const unreachable = () => Promise.reject(new TypeError('failed'));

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
const type = (label: string, text: string) => {
  fireEvent.change(screen.getByLabelText(label), { target: { value: text } });
};
const valueOf = (label: string) => screen.getByLabelText<HTMLInputElement>(label).value;
const bodyOf = (what: string) => asked.filter((one) => one.what === what).at(-1)?.body;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
async function open(address: string) {
  window.history.replaceState(null, '', address);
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
    'GET session': session('SUPER_ADMIN'),
    'GET status': () => Response.json({ status: 'running' }),
    'POST settings/history': () => Response.json({ changes: [], more: false }),
    'POST settings/open-work': () => Response.json({ count: 3 }),
    'POST email-wordings/history': () => Response.json({ versions: [], more: false }),
  };
  server.mockImplementation(async (request) => {
    const what = `${request.method} ${request.url.replace(/^.*\/api\/staff\//, '')}`;
    const text = await request.text();
    asked.push({ what, body: text ? JSON.parse(text) : undefined });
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

interface Api {
  components: { schemas: Record<string, { enum?: string[] }> };
}
const api = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as Api;
const namesOf = (schema: string) => api.components.schemas[schema]?.enum ?? [];

const setting = (name: string, more: Partial<SettingNow> = {}): SettingNow => ({
  setting: name as SettingName,
  group: 'SIGNING_IN',
  unit: 'MINUTES',
  running: 'GIVES_ACCESS',
  value: 10,
  source: 'STARTING_VALUE',
  standard: 10,
  standardSource: 'STARTING_VALUE',
  lowest: 5,
  highest: 60,
  ofPractices: false,
  openWork: false,
  ...more,
});
const LOCK = setting('SIGN_IN_LOCK', { running: 'PROTECTS' });
const LOCK_NAME = words.limits.name.SIGN_IN_LOCK;
const gives = (...settings: SettingNow[]) => {
  answers['GET settings'] = () => Response.json({ settings });
};
const saves = (now: SettingNow, everywhere = true) => {
  answers['POST settings'] = () => Response.json({ now, everywhere });
};

describe('the settings for the Super Admin', () => {
  /** A new one without words doesn't get past here. It grows with each setting, so it has more time. */
  it('show every setting that the server knows, with its words', async () => {
    const names = namesOf('Setting');
    expect(names.length).toBeGreaterThan(40);
    expect(Object.keys(words.limits.name).sort()).toEqual([...names].sort());
    expect(Object.keys(words.limits.about).sort()).toEqual([...names].sort());
    gives(...names.map((name) => setting(name)));
    await open('/settings');

    expect(heading()).toBe('Settings');
    // Asked for once, because each question looks at the whole page.
    const titles = screen
      .getAllByRole('heading', { level: 3 })
      .map(({ textContent }) => textContent);
    const known = new Set<string>(Object.values(words.limits.about));
    const abouts = screen
      .getAllByText((text) => known.has(text))
      .map(({ textContent }) => textContent);
    for (const name of names as SettingName[]) {
      expect(titles.filter((one) => one === words.limits.name[name])).toHaveLength(1);
      expect(abouts.filter((one) => one === words.limits.about[name])).toHaveLength(1);
    }
  }, 20_000);

  it('are found by the words in them', async () => {
    gives(LOCK, setting('INVITATION', { group: 'ACCOUNTS', unit: 'DAYS' }));
    await open('/settings');
    type('Search the settings', 'INVITATION works');

    expect(screen.getByText('1 setting')).toBeTruthy();
    expect(screen.getAllByRole('heading', { level: 3 })).toHaveLength(1);
    expect(screen.queryByRole('heading', { name: 'Signing in' })).toBeNull();
    type('Search the settings', 'nothing like this');
    expect(screen.getByText('No setting has these words.')).toBeTruthy();
  });

  it('are found by the name of their group', async () => {
    gives(LOCK, setting('INVITATION', { group: 'ACCOUNTS', unit: 'DAYS' }));
    await open('/settings');
    type('Search the settings', 'accounts and INVITATIONS');

    expect(screen.getAllByRole('heading', { level: 3 })).toHaveLength(1);
    expect(screen.getByRole('heading', { name: words.limits.name.INVITATION })).toBeTruthy();
  });

  /** Q-18. Only numbers and a few lists can be changed, and never whether something protects. */
  it('have no switch for a protection', async () => {
    const isChoice = (name: string) =>
      ['WHO_MAY_CONFIRM', 'NO_USB_STICKS'].includes(name) || name.startsWith('ACCEPT_');
    const opensWork = ['REQUEST_TO_SIGN', 'REQUEST_TO_SEND', 'UPLOAD_LINK'];
    const all = namesOf('Setting').map((name) =>
      setting(name, {
        unit: isChoice(name) ? 'CHOICE' : 'DAYS',
        ...(isChoice(name) && { value: 1, standard: 2, lowest: 1, highest: 2 }),
        ...{ source: 'PLATFORM', openWork: opensWork.includes(name) },
      }),
    );
    gives(...all);
    await open('/settings');
    expect(screen.queryByRole('checkbox')).toBeNull();
    for (const button of screen.getAllByRole('button', { name: /^Change:/ })) {
      fireEvent.click(button);
    }
    await pass(0);

    expect(screen.queryByRole('switch')).toBeNull();
    expect(screen.queryByRole('radio')).toBeNull();
    const ticks = screen
      .getAllByRole<HTMLInputElement>('checkbox')
      .map((tick) => tick.labels?.[0]?.textContent ?? '')
      .filter((label) => !label.startsWith('Use the standard value: '));
    expect(ticks).toEqual(opensWork.map(() => words.limits.openWork));
    expect(screen.getAllByRole('combobox')).toHaveLength(8);
  });

  it.each(NOTES)('warn before %s is changed', async (name) => {
    gives(setting(name));
    await open('/settings');
    expect(screen.queryByText(words.limits.note[name], { exact: false })).toBeNull();
    await press(`Change: ${words.limits.name[name]}`);

    expect(screen.getByText(words.limits.note[name], { exact: false })).toBeTruthy();
  });

  it.each(['TABLET_IDLE', 'PHONE_IDLE', 'SIGNING_LONGEST'] as const)(
    'say that a longer %s counts for a form that is open, too',
    async (name) => {
      gives(setting(name));
      await open('/settings');
      await press(`Change: ${words.limits.name[name]}`);

      expect(screen.getByText(words.limits.running.OF_A_FORM)).toBeTruthy();
      expect(screen.queryByText(/only for new ones/)).toBeNull();
    },
  );

  it('say that a longer time counts for a Request that is open, too', async () => {
    gives(setting('LINK_IDLE'));
    await open('/settings');
    await press(`Change: ${words.limits.name.LINK_IDLE}`);

    expect(screen.getByText(words.limits.running.OF_A_LINK)).toBeTruthy();
    expect(screen.queryByText(/only for new ones/)).toBeNull();
  });

  it('save another value, with what was seen before', async () => {
    gives(LOCK);
    await open('/settings');
    expect(screen.getByText('10 minutes')).toBeTruthy();
    expect(screen.getByText('5 to 60 minutes')).toBeTruthy();
    expect(screen.getByText('Standard value')).toBeTruthy();
    await press(`Change: ${LOCK_NAME}`);
    expect(document.activeElement).toBe(screen.getByLabelText('New time in minutes'));
    // Nothing to go back to.
    expect(screen.queryByRole('checkbox')).toBeNull();
    type('New time in minutes', ' 20 ');
    saves({ ...LOCK, value: 20, source: 'PLATFORM' });
    await press('Save this value');

    expect(bodyOf('POST settings')).toEqual({
      ...{ setting: 'SIGN_IN_LOCK', value: 20, seenValue: 10, seenSource: 'STARTING_VALUE' },
      ...{ openWork: false, pressedBy: EMAIL },
    });
    const news = screen.getByText('Saved. The value is 20 minutes now.');
    expect(document.activeElement).toBe(news);
    expect(screen.getByText('Chosen by FilesAcross for all practices')).toBeTruthy();
    // A shorter session can count at once.
    expect(asked.filter(({ what }) => what === 'GET session').length).toBeGreaterThan(1);
  });

  it.each(['4', '61', '', '5.5', '-10', 'ten', '1e1', '1,5', '1 0', '1,,0', '1 000'])(
    'refuse "%s" with the range, before the server is asked',
    async (typed) => {
      gives(LOCK);
      await open('/settings');
      await press(`Change: ${LOCK_NAME}`);
      type('New time in minutes', typed);
      await press('Save this value');

      const text = 'Nothing was saved. Enter a whole number from 5 to 60 minutes.';
      expect(screen.getByText(text)).toBeTruthy();
      expect(document.activeElement).toBe(screen.getByLabelText('New time in minutes'));
      expect(valueOf('New time in minutes')).toBe(typed);
      expect(bodyOf('POST settings')).toBeUndefined();
    },
  );

  it('take a big number as people write it', async () => {
    const many = setting('NEW_REQUESTS_PER_DAY', { unit: 'COUNT', highest: 9_000_000 });
    gives(many);
    await open('/settings');
    for (const [typed, value] of [
      ['5,000', 5000],
      ['5 000', 5000],
      ['5\u00a0000', 5000],
      ['1,234,567', 1_234_567],
    ] as const) {
      await press(`Change: ${words.limits.name.NEW_REQUESTS_PER_DAY}`);
      type('New number', typed);
      saves({ ...many, value, source: 'STARTING_VALUE' });
      await press('Save this value');
      expect(bodyOf('POST settings')).toMatchObject({ value });
      cleanup();
      gives(many);
      await open('/settings');
    }
    await press(`Change: ${words.limits.name.NEW_REQUESTS_PER_DAY}`);
    type('New number', '1,234 567');
    asked = [];
    await press('Save this value');
    expect(bodyOf('POST settings')).toBeUndefined();
  });

  /** Then it stays when the standard value changes. */
  it('can keep the standard value as a chosen one', async () => {
    gives(LOCK);
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    expect(screen.getByText(new RegExp(words.limits.keepHelp))).toBeTruthy();
    saves({ ...LOCK, source: 'PLATFORM' });
    await press('Save this value');

    expect(bodyOf('POST settings')).toMatchObject({ value: 10, seenSource: 'STARTING_VALUE' });
    expect(screen.getByText('Chosen by FilesAcross for all practices')).toBeTruthy();
  });

  it('say when a value is the same already', async () => {
    gives({ ...LOCK, source: 'PLATFORM' });
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    await press('Save this value');

    expect(screen.getByText('That is the value already, so nothing was changed.')).toBeTruthy();
    expect(bodyOf('POST settings')).toBeUndefined();
  });

  it('go back to the standard value', async () => {
    gives({ ...LOCK, value: 20, source: 'PLATFORM' });
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    fireEvent.click(screen.getByLabelText('Use the standard value: 10 minutes'));
    expect(screen.queryByLabelText('New time in minutes')).toBeNull();
    saves(LOCK);
    await press('Save this value');

    expect(bodyOf('POST settings')).toEqual({
      ...{ setting: 'SIGN_IN_LOCK', standard: true, seenValue: 20, seenSource: 'PLATFORM' },
      seenStandard: 10,
      ...{ openWork: false, pressedBy: EMAIL },
    });
    expect(screen.getByText('Standard value')).toBeTruthy();
  });

  it('say which other setting it contradicts, and keep what was typed', async () => {
    gives(LOCK, setting('TABLET_IDLE'));
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    type('New time in minutes', '20');
    answers['POST settings'] = problem(422, 'setting-contradicts', {
      ...{ other: 'TABLET_IDLE', otherValue: 10, lowest: 5, highest: 15 },
    });
    await press('Save this value');

    expect(
      screen.getByText(
        `Nothing was saved, because it doesn't fit another setting. "${words.limits.name.TABLET_IDLE}" is 10 minutes now. With that, this one can go from 5 to 15 minutes.`,
      ),
    ).toBeTruthy();
    expect(valueOf('New time in minutes')).toBe('20');
  });

  /** Each number has the unit of its own setting. */
  it('name each of two that contradict in its own unit', async () => {
    const warning = setting('REQUEST_WARNING', { unit: 'DAYS', lowest: 1, highest: 30 });
    gives(warning, setting('REQUEST_TO_SEND', { unit: 'MONTHS', value: 1 }));
    await open('/settings');
    await press(`Change: ${words.limits.name.REQUEST_WARNING}`);
    type('New time in days', '30');
    answers['POST settings'] = problem(422, 'setting-contradicts', {
      ...{ other: 'REQUEST_TO_SEND', otherValue: 1, lowest: 1, highest: 27 },
    });
    await press('Save this value');

    const text = screen.getByText(/doesn't fit another setting/).textContent;
    expect(text).toContain(`"${words.limits.name.REQUEST_TO_SEND}" is 1 month now.`);
    expect(text).toContain('from 1 to 27 days.');
  });

  it('show a newer value of somebody else, and keep what was typed', async () => {
    gives(LOCK);
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    type('New time in minutes', '20');
    answers['POST settings'] = problem(409, 'setting-changed');
    gives({ ...LOCK, value: 30, source: 'PLATFORM' });
    await press('Save this value');

    expect(screen.getByText(words.limits.changed)).toBeTruthy();
    expect(screen.getByText('30 minutes')).toBeTruthy();
    expect(valueOf('New time in minutes')).toBe('20');
    saves({ ...LOCK, value: 20, source: 'PLATFORM' });
    await press('Save this value');
    expect(bodyOf('POST settings')).toMatchObject({ seenValue: 30, seenSource: 'PLATFORM' });
  });

  it('never say "saved" without an answer', async () => {
    gives(LOCK);
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    type('New time in minutes', '20');
    answers['POST settings'] = unreachable;
    await press('Save this value');

    expect(screen.getByText(words.limits.problem)).toBeTruthy();
    expect(screen.queryByText(/^Saved/)).toBeNull();
    expect(valueOf('New time in minutes')).toBe('20');
  });

  it('say when it does not count everywhere yet', async () => {
    gives(LOCK);
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    type('New time in minutes', '20');
    saves({ ...LOCK, value: 20, source: 'PLATFORM' }, false);
    await press('Save this value');

    expect(screen.getByText(/^Saved\..*It doesn't count everywhere yet/)).toBeTruthy();
  });

  describe('for open Requests', () => {
    const TIME = setting('REQUEST_TO_SIGN', {
      ...{ unit: 'DAYS', running: 'GIVEN_DEADLINE', openWork: true, ofPractices: true },
      source: 'PLATFORM',
    });
    const CHANGE = `Change: ${words.limits.name.REQUEST_TO_SIGN}`;
    const tick = () => screen.getByLabelText<HTMLInputElement>(words.limits.openWork);
    beforeEach(() => {
      gives(TIME);
    });

    it('count only when somebody wants that', async () => {
      await open('/settings');
      await press(CHANGE);
      type('New time in days', '20');
      expect(tick().checked).toBe(false);
      fireEvent.click(tick());
      saves({ ...TIME, value: 20 });
      await press('Save this value');

      expect(bodyOf('POST settings')).toMatchObject({ value: 20, openWork: true });
    });

    /** The value was saved before without them. */
    it('can count for them later, too', async () => {
      await open('/settings');
      await press(CHANGE);
      fireEvent.click(tick());
      saves(TIME);
      await press('Save this value');

      expect(bodyOf('POST settings')).toMatchObject({ value: 10, openWork: true });
    });

    it('are counted when the form opens, and again the next time', async () => {
      await open('/settings');
      const counts = () => asked.filter(({ what }) => what === 'POST settings/open-work');
      expect(counts()).toHaveLength(0);
      await press(CHANGE);
      expect(screen.getByText(/^Otherwise .* 3 Requests are open now\.$/)).toBeTruthy();
      expect(counts().at(-1)?.body).toEqual({ setting: 'REQUEST_TO_SIGN' });
      await press('Close without changing it');
      answers['POST settings/open-work'] = () => Response.json({ count: 0 });
      await press(CHANGE);
      // Somebody can start one a moment later.
      expect(screen.getByText(/^Otherwise .* 0 Requests are open now\.$/)).toBeTruthy();
      expect(tick()).toBeTruthy();
    });

    it.each([
      () => Response.json({ count: null }),
      problem(503, 'database-unavailable'),
      unreachable,
    ])('can be changed also when nobody could count them', async (answer) => {
      answers['POST settings/open-work'] = answer;
      await open('/settings');
      await press(CHANGE);

      expect(screen.getByText(new RegExp(`${words.limits.openUnknown}$`))).toBeTruthy();
      expect(tick()).toBeTruthy();
    });
  });

  it('show earlier values, and fill one in without saving it', async () => {
    gives({ ...LOCK, value: 20, source: 'PLATFORM' });
    answers['POST settings/history'] = () =>
      Response.json({
        changes: [
          {
            ...{ id: '1', at: '2026-12-24T01:00:00Z', by: 'Robin Invented' },
            ...{ oldValue: 10, newValue: 20, oldSource: 'STARTING_VALUE', newSource: 'PLATFORM' },
            openWork: false,
          },
        ],
        more: false,
      });
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    expect(screen.getByText('From 10 minutes (standard) to 20 minutes')).toBeTruthy();
    expect(screen.getByText(/, by Robin Invented$/)).toBeTruthy();
    await press('Use this value again: 10 minutes');

    expect(screen.getByText('10 minutes is filled in. Nothing is saved yet.')).toBeTruthy();
    expect(
      screen.getByLabelText<HTMLInputElement>('Use the standard value: 10 minutes').checked,
    ).toBe(true);
    expect(bodyOf('POST settings')).toBeUndefined();
  });

  /** Only one of the two follows the standard value. */
  it('offer an earlier value with the same number', async () => {
    gives(LOCK);
    answers['POST settings/history'] = () =>
      Response.json({
        changes: [
          {
            ...{ id: '1', at: '2026-12-24T01:00:00Z', by: null, openWork: true },
            ...{ oldValue: 10, newValue: 10, oldSource: 'PLATFORM', newSource: 'STARTING_VALUE' },
          },
          {
            ...{ id: '2', at: '2026-12-23T01:00:00Z', by: null, openWork: false },
            ...{ oldValue: 10, newValue: 10, oldSource: 'STARTING_VALUE', newSource: null },
          },
        ],
        more: true,
      });
    await open('/settings');
    await press(`Change: ${LOCK_NAME}`);
    expect(screen.getAllByText(/, by somebody$/)).toHaveLength(2);
    expect(screen.getByText(words.limits.earlierMore)).toBeTruthy();
    // Not for the one that is so now.
    await press('Use this value again: 10 minutes');
    saves({ ...LOCK, source: 'PLATFORM' });
    await press('Save this value');

    expect(bodyOf('POST settings')).toMatchObject({ value: 10 });
  });

  it('offer no form for the one that is fixed', async () => {
    gives(setting('RECOVERY_CODES', { unit: 'COUNT', lowest: 10, highest: 10 }));
    await open('/settings');

    expect(screen.getByText("This one can't be changed.")).toBeTruthy();
    expect(screen.queryByRole('button', { name: /^Change:/ })).toBeNull();
  });

  it('switch a sentence on and off by its words', async () => {
    gives(
      setting('NO_USB_STICKS', {
        ...{ unit: 'CHOICE', running: 'NOTHING', value: 1, standard: 1, lowest: 1, highest: 2 },
      }),
    );
    await open('/settings');
    expect(screen.getByText('On')).toBeTruthy();
    expect(document.body.textContent).toContain(words.limits.about.NO_USB_STICKS);
    await press(`Change: ${words.limits.name.NO_USB_STICKS}`);
    expect(document.body.textContent).toContain(words.limits.note.NO_USB_STICKS);
    type('New choice', '2');
    answers['POST settings'] = () => new Promise(() => undefined);
    await press('Save this value');
    expect(bodyOf('POST settings')).toMatchObject({ value: 2 });
  });

  it('offer who may confirm by its words', async () => {
    gives(
      setting('WHO_MAY_CONFIRM', {
        ...{ unit: 'CHOICE', running: 'NOTHING', value: 1, standard: 1, lowest: 1, highest: 2 },
      }),
    );
    await open('/settings');
    expect(screen.getByText('Checked practices, by a phone call')).toBeTruthy();
    await press(`Change: ${words.limits.name.WHO_MAY_CONFIRM}`);
    type('New choice', '2');
    let refuse: (reason: Error) => void = () => undefined;
    answers['POST settings'] = () =>
      new Promise((_, reject) => {
        refuse = reject;
      });
    await press('Save this value');
    // What is being sent stays what is shown.
    type('New choice', '1');
    expect(valueOf('New choice')).toBe('2');
    expect(screen.getByLabelText('New choice').getAttribute('aria-disabled')).toBe('true');
    refuse(new TypeError('failed'));
    await pass(0);

    expect(bodyOf('POST settings')).toMatchObject({ value: 2 });
    type('New choice', '1');
    expect(valueOf('New choice')).toBe('1');
  });

  it('can be loaded again', async () => {
    answers['GET settings'] = unreachable;
    await open('/settings');
    expect(screen.getByText(words.limits.loadFailed)).toBeTruthy();
    gives(LOCK);
    await press('Try again');

    expect(screen.getByText(LOCK_NAME)).toBeTruthy();
  });
});

describe('the settings of a practice', () => {
  const own = `practices/${PRACTICE}/settings`;
  const CODE = setting('SIGNING_CODE', { source: 'PLATFORM', standardSource: 'PLATFORM' });

  beforeEach(() => {
    answers['GET session'] = session('PRACTICE_ADMIN');
    answers[`GET ${own}`] = () => Response.json({ settings: [CODE] });
    answers[`POST ${own}/history`] = () => Response.json({ changes: [], more: false });
  });

  it('are its own', async () => {
    await open('/settings');
    expect(heading()).toBe('Times and limits');
    expect(screen.getByText('Chosen by FilesAcross for all practices')).toBeTruthy();
    await press(`Change: ${words.limits.name.SIGNING_CODE}`);
    type('New time in minutes', '15');
    answers[`POST ${own}`] = () =>
      Response.json({ now: { ...CODE, value: 15, source: 'PRACTICE' }, everywhere: true });
    await press('Save this value');

    expect(screen.getByText('Chosen by your practice')).toBeTruthy();
    await press(`Change: ${words.limits.name.SIGNING_CODE}`);
    expect(screen.getByLabelText('Use the standard value: 10 minutes')).toBeTruthy();
  });

  it('have a limit of changes, with its end', async () => {
    await open('/settings');
    await press(`Change: ${words.limits.name.SIGNING_CODE}`);
    type('New time in minutes', '15');
    answers[`POST ${own}`] = problem(429, 'setting-limit', { nextAt: '2026-12-25T01:00:00Z' });
    await press('Save this value');

    expect(screen.getByText(/too many times within 24 hours/).textContent).toMatch(/at .+ on .+\./);
  });

  it('are not there for Staff', async () => {
    answers['GET session'] = session('STAFF');
    answers[`GET practices/${PRACTICE}/checks`] = unreachable;
    await open('/settings');

    expect(heading()).toBe('Home');
    expect(screen.queryByRole('link', { name: 'Times and limits' })).toBeNull();
    expect(asked.some(({ what }) => what.includes('settings'))).toBe(false);
  });
});

const invitation: EmailWording = {
  template: 'INVITATION',
  audience: 'PEOPLE_OF_A_PRACTICE',
  version: 0,
  subject: 'Standard subject',
  body: 'Standard text\n\n{LINK}',
  standard: true,
  fits: true,
  standardSubject: 'Standard subject',
  standardBody: 'Standard text\n\n{LINK}',
  fields: ['PRACTICE_NAME', 'LINK'],
  sentences: ['It works once.'],
};
const NAME = words.emailWords.name.INVITATION;
const CHECK = 'Check it and show the email';

describe('the words of the emails', () => {
  const givesEmails = (...emails: EmailWording[]) => {
    answers['GET email-wordings'] = () => Response.json({ emails });
  };
  const previews = (subject: string, body: string) => {
    answers['POST email-wordings/preview'] = () => Response.json({ subject, body });
  };
  beforeEach(() => {
    givesEmails(invitation);
  });

  it('have a name for every email, field and problem that the server knows', () => {
    const { name, field, wrong, audience } = words.emailWords;
    for (const [texts, schema] of [
      [name, 'Template'],
      [field, 'Field'],
      [wrong, 'WordsProblem'],
      [audience, 'Audience'],
    ] as const) {
      expect(namesOf(schema).length).toBeGreaterThan(3);
      expect(Object.keys(texts).sort()).toEqual([...namesOf(schema)].sort());
    }
  });

  /** Both go to an Old Practice, and only the first one leaves with bold lines. */
  it.each([
    ['REQUEST', true],
    ['UPLOAD_CODE', false],
  ] as const)('say whether a line of %s can be bold: %s', async (email, can) => {
    givesEmails({ ...invitation, template: email, audience: 'OUTSIDER' });
    await open('/email-words');
    await press(`Change: ${words.emailWords.name[email]}`);

    expect(screen.queryAllByText(words.emailWords.bodyHelpBold)).toHaveLength(can ? 1 : 0);
    expect(screen.queryAllByText(words.emailWords.bodyHelp)).toHaveLength(can ? 0 : 1);
  });

  it('are only saved after they were seen as an email', async () => {
    await open('/email-words');
    expect(heading()).toBe('Words of the emails');
    await press(`Change: ${NAME}`);
    expect(screen.getByText('{PRACTICE_NAME}')).toBeTruthy();
    expect(screen.getByText('It works once.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Save these words' })).toBeNull();
    type('Subject', 'Come in');
    previews('Come in', 'Hello\n\n**Look**\nhttps://app.invented.example/join#example <b>');
    await press(CHECK);

    const preview = screen.getByRole('region', { name: words.emailWords.preview });
    expect(document.activeElement).toBe(preview);
    expect(within(preview).getByText('Look').tagName).toBe('STRONG');
    expect(within(preview).queryByRole('link')).toBeNull();
    expect(preview.textContent).toContain('#example <b>');
    // Other words must be seen again.
    type('Text', 'Other {LINK}');
    expect(screen.queryByRole('region', { name: words.emailWords.preview })).toBeNull();
    await press(CHECK);
    answers['POST email-wordings'] = () =>
      Response.json({ ...invitation, version: 1, subject: 'Come in', standard: false });
    await press('Save these words');

    expect(bodyOf('POST email-wordings')).toEqual({
      ...{ template: 'INVITATION', subject: 'Come in', body: 'Other {LINK}' },
      ...{ seenVersion: 0, pressedBy: EMAIL },
    });
    expect(document.activeElement).toBe(screen.getByText(words.emailWords.saved));
    expect(screen.getByText('Changed by the Super Admin')).toBeTruthy();
  });

  it('show everything that is wrong beside its field', async () => {
    await open('/email-words');
    await press(`Change: ${NAME}`);
    answers['POST email-wordings/preview'] = problem(422, 'email-words-wrong', {
      wrong: [
        { problem: 'ANGLE_BRACKET', part: 'SUBJECT' },
        { problem: 'WEB_ADDRESS', part: 'BODY', what: 'www.evil.example' },
        { problem: 'FIELD_MISSING', what: 'PRACTICE_NAME' },
      ],
    });
    await press(CHECK);

    const subject = screen.getByLabelText('Subject');
    expect(document.activeElement).toBe(subject);
    expect(screen.getByText("The signs < and > can't be used.")).toBeTruthy();
    const under = screen.getByText(/www\.evil\.example/).textContent;
    expect(under).toContain('The field PRACTICE_NAME is missing.');
    expect(screen.queryByRole('button', { name: 'Save these words' })).toBeNull();
  });

  it('keep what was typed when somebody else was first', async () => {
    await open('/email-words');
    await press(`Change: ${NAME}`);
    type('Subject', 'Mine');
    previews('Mine', 'x');
    await press(CHECK);
    answers['POST email-wordings'] = problem(409, 'email-words-changed');
    givesEmails({ ...invitation, version: 4, subject: 'Theirs', standard: false });
    await press('Save these words');

    expect(screen.getByText(words.emailWords.changed)).toBeTruthy();
    expect(screen.getByText('Theirs')).toBeTruthy();
    expect(valueOf('Subject')).toBe('Mine');
    answers['POST email-wordings'] = unreachable;
    await press('Save these words');
    expect(bodyOf('POST email-wordings')).toMatchObject({ seenVersion: 4 });
    expect(screen.getByText(words.emailWords.problem)).toBeTruthy();
  });

  it('go back to the standard words, and to an earlier version', async () => {
    givesEmails({ ...invitation, version: 2, subject: 'Second', body: 'B', standard: false });
    answers['POST email-wordings/history'] = () =>
      Response.json({
        versions: [
          { version: 2, at: '2026-12-24T02:00:00Z', by: 'Robin', subject: 'Second', body: 'B' },
          { version: 1, at: '2026-12-24T01:00:00Z', by: null, subject: 'First', body: 'A' },
        ],
        more: false,
      });
    await open('/email-words');
    await press(`Change: ${NAME}`);
    await press('Fill in version 1 again');
    expect(valueOf('Subject')).toBe('First');
    expect(valueOf('Text')).toBe('A');
    await press('Fill in the standard words');
    expect(valueOf('Subject')).toBe('Standard subject');
    previews('Standard subject', 'x');
    await press(CHECK);
    answers['POST email-wordings'] = () => Response.json({ ...invitation, version: 3 });
    await press('Save these words');

    expect(bodyOf('POST email-wordings')).toEqual({
      ...{ template: 'INVITATION', standard: true, seenVersion: 2, pressedBy: EMAIL },
    });
    expect(screen.getByText('The standard words')).toBeTruthy();
  });

  /** As the server says it: with null for the words that count then. */
  it('fill in the standard words of an earlier version that had them', async () => {
    givesEmails({ ...invitation, version: 2, subject: 'Second', body: 'B', standard: false });
    answers['POST email-wordings/history'] = () =>
      Response.json({
        versions: [
          { version: 2, at: '2026-12-24T02:00:00Z', by: 'Robin', subject: 'Second', body: 'B' },
          { version: 1, at: '2026-12-24T01:00:00Z', by: 'Robin', subject: null, body: null },
        ],
        more: true,
      });
    await open('/email-words');
    await press(`Change: ${NAME}`);
    expect(screen.getByText('The standard words')).toBeTruthy();
    expect(screen.queryByText('Show the text of version 1')).toBeNull();
    expect(screen.getByText(words.emailWords.earlierMore)).toBeTruthy();
    type('Subject', 'Typed');
    await press('Fill in version 1 again');

    expect(valueOf('Subject')).toBe('Standard subject');
    expect(valueOf('Text')).toBe('Standard text\n\n{LINK}');
  });

  it('say that the mark is not in every email', async () => {
    previews('Urgent: Records', 'x');
    await open('/email-words');
    await press(`Change: ${NAME}`);
    await press(CHECK);
    expect(screen.queryByText(new RegExp(words.emailWords.previewMark))).toBeNull();
    cleanup();
    givesEmails({ ...invitation, fields: ['URGENT', 'LINK'] });
    await open('/email-words');
    await press(`Change: ${NAME}`);
    await press(CHECK);

    expect(screen.getByText(new RegExp(words.emailWords.previewMark))).toBeTruthy();
  });

  it('say when saved words are not used any more', async () => {
    givesEmails({ ...invitation, version: 1, fits: false });
    await open('/email-words');

    expect(screen.getByText(words.emailWords.fitsNoMore)).toBeTruthy();
  });

  it('are not there for a practice', async () => {
    answers['GET session'] = session('PRACTICE_ADMIN');
    answers[`GET practices/${PRACTICE}/checks`] = unreachable;
    await open('/email-words');

    expect(heading()).toBe('Home');
    expect(asked.some(({ what }) => what.includes('email-wordings'))).toBe(false);
  });
});

describe('the tick to remember a computer', () => {
  const signsIn = async (remembered: () => Response | Promise<Response>) => {
    answers['GET session'] = problem(401, 'not-signed-in');
    answers['GET remembered-computers'] = () =>
      Response.json({ remembered: false, possible: true });
    await open('/');
    type('Email address', EMAIL);
    type('Password', 'invented words for this');
    type('6-digit code', '123456');
    fireEvent.click(screen.getByRole('checkbox'));
    answers['POST session'] = () => new Response(null, { status: 204 });
    answers['GET session'] = session('SUPER_ADMIN');
    answers['GET remembered-computers'] = remembered;
    await press('Sign in');
    expect(heading()).toBe('Home');
  };

  /** Practices can have it while the Super Admin doesn't, and nobody has signed in before that. */
  it('says afterwards when it did nothing', async () => {
    await signsIn(() => Response.json({ remembered: false, possible: true }));
    expect(screen.getByText(words.signIn.notRemembered)).toBeTruthy();
    fireEvent.click(screen.getByRole('link', { name: 'Colours' }));
    await pass(0);
    expect(screen.queryByText(words.signIn.notRemembered)).toBeNull();
  });

  it.each([() => Response.json({ remembered: true, possible: true }), unreachable])(
    'says nothing when it worked, or when nobody knows',
    async (answer) => {
      await signsIn(answer);
      expect(screen.queryByText(words.signIn.notRemembered)).toBeNull();
    },
  );

  it.each([true, false])('is there only when that is possible: %s', async (possible) => {
    answers['GET session'] = problem(401, 'not-signed-in');
    answers['GET remembered-computers'] = () => Response.json({ remembered: false, possible });
    await open('/');

    expect(heading()).toBe('Sign in');
    expect(screen.queryAllByRole('checkbox')).toHaveLength(possible ? 1 : 0);
  });
});
