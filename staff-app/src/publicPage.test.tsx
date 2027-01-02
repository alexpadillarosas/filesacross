import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import { PrimeReactProvider } from 'primereact/api';
import { BrowserRouter } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { forgetHelp, keepHelp } from './api/helpEntry';
import { nameOfPalette } from './api/palette';
import type { PublicPage } from './api/publicPage';
import { App } from './App';
import './i18n';
import { PRIMEREACT } from './shared/primereact';

/** The public page, where the patients of a practice start (Story 7.2). */

const NAME = 'Invented Clinic';
const PRACTICE = '0190c1a0-0000-7000-8000-000000000001';
const SEE = `GET practices/${PRACTICE}/public-page`;
const ON = `POST practices/${PRACTICE}/public-page/on`;
const OFF = `POST practices/${PRACTICE}/public-page/off`;
const ALL = `GET practices/${PRACTICE}/public-page/addresses`;
const ADD = `POST practices/${PRACTICE}/public-page/addresses`;
const DETAILS = `practices/${PRACTICE}/details`;
const START = 'secure.localhost/p/';

const problem =
  (status: number, code: string, more = {}) =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
const unreachable = () => Promise.reject(new TypeError('failed'));
const OURS = nameOfPalette(LAVENDER);
const session =
  (role: string, more = {}) =>
  () =>
    Response.json({
      ...{ role, state: 'SIGNED_IN', email: 'robin.invented@clinic.example', helpEnded: false },
      ...(role !== 'SUPER_ADMIN' && { practice: PRACTICE, timeZone: 'Australia/Sydney' }),
      ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
      ...{ endsInSeconds: 28_800, warnInSeconds: 28_200 },
      ...more,
    });
const details = (version: number) => () =>
  Response.json({
    ...{ version, name: NAME, abn: '47999999901', phone: '0255501234', missing: [] },
    check: { version: 1, checked: true, stopped: false, changed: [] },
  });

const CHECKED = { name: NAME, phone: '0255501234' };
/** Checked, and never switched on. */
const NEW = {
  ...{ version: 0, available: true, on: false, addresses: [], missingChecks: [], start: START },
  ...{ now: CHECKED, checked: CHECKED, proposal: 'invented-clinic' },
} as unknown as PublicPage;
const addressOf = (address: string, byPractice = true) => ({
  ...{ address, link: `https://${START}${address}`, byPractice },
  addedAt: '2026-12-20T04:05:00Z',
});
const IS_ON = {
  ...{ ...NEW, version: 1, on: true, proposal: undefined },
  addresses: [addressOf('invented-clinic')],
} as unknown as PublicPage;
const IS_OFF: PublicPage = { ...IS_ON, version: 2, on: false };
const page =
  (now: PublicPage, more: object = {}) =>
  () =>
    Response.json({ ...now, ...more });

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
const LABEL = 'Address of the page';
/** The answer to the question before an address is taken. */
const TAKE = 'Yes, take it and switch on';
const field = () => screen.getByLabelText<HTMLInputElement>(LABEL);
const type = (text: string) => {
  fireEvent.change(field(), { target: { value: text } });
};
const described = () =>
  (field().getAttribute('aria-describedby') ?? '')
    .split(' ')
    .map((id) => document.getElementById(id)?.textContent)
    .join(' ');
const bodyOf = (what: string) => asked.filter((one) => one.what === what).at(-1)?.body;
const times = (what: string) => asked.filter((one) => one.what === what).length;
const text = () => document.body.textContent;
const focused = () => document.activeElement?.textContent;
const heading = () => screen.getByRole('heading', { level: 1 }).textContent;
const badge = () => screen.getByText('Public page (optional)').nextSibling?.textContent;
const button = (name: string) => screen.queryByRole('button', { name });
async function open(address: string) {
  window.history.replaceState(null, '', address);
  const shown = render(
    <PrimeReactProvider value={PRIMEREACT}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </PrimeReactProvider>,
  );
  await pass(0);
  return shown;
}
/** The answer comes when the test says so. */
function later(what: string) {
  let give: (response: Response) => void = () => undefined;
  answers[what] = () =>
    new Promise((resolve) => {
      give = resolve;
    });
  return async (answer: () => Response) => {
    give(answer());
    await pass(0);
  };
}

beforeEach(() => {
  vi.useFakeTimers();
  asked = [];
  answers = {
    'GET session': session('PRACTICE_ADMIN'),
    'GET status': () => Response.json({ status: 'running' }),
    [`GET ${DETAILS}`]: details(1),
    [SEE]: page(NEW),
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
  forgetHelp();
  server.mockReset();
  vi.useRealTimers();
});

describe('the public page in the settings', () => {
  /** CLOSED. */
  it('says only that there are none where the server has them closed', async () => {
    answers[SEE] = page(NEW, { available: false, proposal: undefined });
    await open('/practice');
    expect(text()).toContain("Public pages aren't available yet.");
    expect(button('Switch on')).toBeNull();
    expect(screen.queryByLabelText(LABEL)).toBeNull();
    expect(badge()).toBe('Optional');
  });

  it('can still be switched off where the server has them closed, and not on again', async () => {
    answers[SEE] = page(IS_ON, { available: false });
    await open('/practice');
    expect(text()).toContain("Public pages aren't available yet.");
    expect(text()).toContain('The page is on.');
    expect(screen.getAllByRole('listitem').at(-1)?.textContent).toMatch(/^invented-clinicChosen/);
    expect(screen.queryByRole('link', { name: 'Print a poster' })).toBeNull();
    expect(badge()).toBe('On');
    await press('Switch off');
    answers[OFF] = page(IS_OFF, { available: false });
    await press('Yes, switch it off');
    expect(bodyOf(OFF)).toEqual({ version: 1 });
    expect(text()).toContain('The page is off.');
    expect(button('Switch on')).toBeNull();
  });

  /** NOT_CHECKED. */
  it('names the checks that are missing instead of the button', async () => {
    answers[SEE] = page(NEW, {
      missingChecks: ['ABN', 'CALL'],
      checked: undefined,
      proposal: undefined,
    });
    await open('/practice');
    expect(text()).toContain('You can switch it on after FilesAcross has checked your practice.');
    expect(text()).toMatch(/Still to be checked: [^,]+, [^,]+/);
    expect(button('Switch on')).toBeNull();
  });

  /** ON. */
  it('is switched on with the address that was typed, and shows its link', async () => {
    await open('/practice');
    expect(field().value).toBe('invented-clinic');
    expect(described()).toContain(`It comes after ${START}`);
    expect(text()).toContain("You can't change this address later.");
    expect(badge()).toBe('Optional');

    type('my-clinic');
    const chosen = { addresses: [addressOf('my-clinic')] };
    answers[ON] = page(IS_ON, chosen);
    // Enter in the field is the same. Nothing is taken before the question is answered.
    fireEvent.submit(field());
    await pass(0);
    expect(focused()).toBe('Take this address for good?');
    expect(text()).toContain(`${START}my-clinic`);
    expect(text()).toContain('It can never be changed or given back.');
    await press('No, choose another one');
    expect(document.activeElement).toBe(field());
    expect(field().value).toBe('my-clinic');
    await press('Switch on');
    expect(times(ON)).toBe(0);
    await press(TAKE);
    expect(bodyOf(ON)).toEqual({ version: 0, address: 'my-clinic' });
    expect(focused()).toBe('The public page is on.');
    expect(badge()).toBe('On');
    expect(screen.queryByLabelText(LABEL)).toBeNull();
    const link = screen.getByRole('link', { name: `https://${START}my-clinic` });
    expect(link.getAttribute('href')).toBe(`https://${START}my-clinic`);
    expect(screen.getByRole('link', { name: 'Print a poster' }).getAttribute('href')).toBe(
      '/practice/poster',
    );
    expect(text()).toContain('To change the address, ask FilesAcross.');
    // The same as was checked, so nothing is compared.
    expect(text()).not.toContain('They see:');
  });

  /** ADDRESS_WRONG. */
  it.each([
    ['address-misshapen', /^.*small letters without accents/],
    ['address-not-free', /This address can't be used/],
  ])('offers another address after %s, and keeps what was typed', async (code, words) => {
    await open('/practice');
    type('Mine!');
    answers[ON] = problem(422, code, { proposal: 'invented-clinic-2' });
    await press('Switch on');
    await press(TAKE);
    expect(document.activeElement).toBe(field());
    expect(described()).toContain('You could take invented-clinic-2.');
    expect(field().value).toBe('Mine!');
    expect(field().getAttribute('aria-invalid')).toBe('true');
    expect(described()).toMatch(words);

    await press('Take invented-clinic-2');
    expect(field().value).toBe('invented-clinic-2');
    expect(described()).not.toMatch(words);
    answers[ON] = page(IS_ON);
    await press('Switch on');
    await press(TAKE);
    expect(bodyOf(ON)).toEqual({ version: 0, address: 'invented-clinic-2' });
  });

  it('offers nothing when the server found nothing, and asks nothing about an empty field', async () => {
    await open('/practice');
    type(' ');
    answers[ON] = problem(422, 'address-misshapen');
    await press('Switch on');
    expect(bodyOf(ON)).toEqual({ version: 0, address: ' ' });
    expect(field().getAttribute('aria-invalid')).toBe('true');
    expect(text()).not.toContain('You could take');
    expect(screen.queryByRole('button', { name: /^Take / })).toBeNull();
  });

  it('says when another address can be tried after too many', async () => {
    await open('/practice');
    answers[ON] = problem(429, 'address-limit', { nextAt: '2027-01-15T03:29:01.25Z' });
    await press('Switch on');
    await press(TAKE);
    expect(focused()).toMatch(/^Nothing was changed, because too many addresses were refused/);
    expect(focused()).toMatch(/at 2:30\s?pm on .*15 January 2027/i);
    expect(field().value).toBe('invented-clinic');
  });

  /** OFF. */
  it('is switched off only after a question, and on again without an address', async () => {
    answers[SEE] = page(IS_ON);
    await open('/practice');
    await press('Switch off');
    expect(focused()).toBe('Switch off the public page?');
    expect(text()).toContain("People who are filling in the form can't finish it.");
    await press('No, keep it on');
    expect(times(OFF)).toBe(0);

    await press('Switch off');
    answers[OFF] = page(IS_OFF);
    await press('Yes, switch it off');
    expect(bodyOf(OFF)).toEqual({ version: 1 });
    expect(focused()).toBe('The public page is off.');
    expect(text()).toContain("Posters and links lead to a page that isn't available.");
    expect(badge()).toBe('Optional');
    expect(screen.queryByRole('link', { name: 'Print a poster' })).toBeNull();
    expect(screen.queryByLabelText(LABEL)).toBeNull();

    answers[ON] = page(IS_ON, { version: 3 });
    await press('Switch on');
    expect(bodyOf(ON)).toEqual({ version: 2 });
    expect(badge()).toBe('On');
  });

  /** TWICE: somebody else was quicker. */
  it.each([
    'public-pages-closed',
    'public-page-changed',
    'practice-not-checked',
    'product-off',
    'practice-suspended',
  ])('says why nothing was changed after %s, and shows the page as it is', async (code) => {
    await open('/practice');
    answers[ON] = problem(409, code);
    answers[SEE] = page(IS_ON);
    await press('Switch on');
    await press(TAKE);
    expect(focused()).toMatch(/Nothing was changed|can't be switched on/);
    expect(badge()).toBe('On');
    expect(text()).toContain('The page is on.');
  });

  it('says that it may be out of date when it could not be loaded after a refusal', async () => {
    answers[SEE] = page(IS_ON);
    await open('/practice');
    await press('Switch off');
    answers[OFF] = problem(409, 'public-page-changed');
    answers[SEE] = unreachable;
    await press('Yes, switch it off');
    expect(focused()).toMatch(/^Nothing was changed/);
    expect(text()).toContain("The server didn't answer, so what you see here can be out of date.");
    expect(text()).toContain('The page is on.');
    expect(badge()).toBeUndefined();
    answers[SEE] = page(IS_OFF);
    await press('Try again');
    expect(text()).not.toContain('out of date');
    expect(text()).toContain('The page is off.');
    expect(badge()).toBe('Optional');
  });

  it('says that it may have happened when no answer came', async () => {
    await open('/practice');
    type('my-clinic');
    answers[ON] = unreachable;
    await press('Switch on');
    await press(TAKE);
    expect(screen.getAllByRole('alert').some((one) => one === document.activeElement)).toBe(true);
    expect(field().value).toBe('my-clinic');
    // The same again is the same for the server.
    answers[ON] = page(IS_ON);
    await press('Switch on');
    await press(TAKE);
    expect(bodyOf(ON)).toEqual({ version: 0, address: 'my-clinic' });
  });

  it('asks again when the page could not be loaded', async () => {
    answers[SEE] = unreachable;
    await open('/practice');
    expect(text()).toContain("The public page can't be shown");
    answers[SEE] = page(IS_ON);
    await press('Try again');
    expect(text()).toContain('The page is on.');
  });

  it('looks again after the details were saved, and a late look hides nothing newer', async () => {
    answers[SEE] = page(IS_ON);
    await open('/practice');
    expect(times(SEE)).toBe(1);
    const look = later(SEE);
    answers[`POST ${DETAILS}`] = details(2);
    await press('Save the details');
    expect(times(SEE)).toBe(2);
    await press('Switch off');
    answers[OFF] = page(IS_OFF);
    await press('Yes, switch it off');
    const again = later(SEE);
    await look(page(IS_ON));
    expect(text()).toContain('The page is off.');
    // It was asked before the press was answered, so it is asked once more.
    expect(times(SEE)).toBe(3);
    await again(page(IS_OFF, { now: { name: 'Another Clinic', phone: '0255509999' } }));
    expect(times(SEE)).toBe(3);
    expect(text()).toContain('The page is off.');
  });

  /** CHECK_ENDED. */
  it('tells what visitors see while something else is saved', async () => {
    answers[SEE] = page(IS_ON, { now: { name: 'Another Clinic', phone: '0255509999' } });
    await open('/practice');
    expect(text()).toContain('They see: Invented Clinic, (02) 5550 1234');
    expect(text()).toContain('You saved: Another Clinic, (02) 5550 9999');
  });

  it.each([
    ['SUSPENDED', 'because the practice is suspended'],
    ['NO_NEW_REQUESTS', "because the practice can't start new requests"],
  ])('says that nobody can open it while the practice is %s', async (stopped, words) => {
    answers[SEE] = page(IS_ON, { stopped });
    await open('/practice');
    expect(text()).toContain("Patients can't open the page at the moment");
    expect(text()).toContain(words);
    // It can still be closed.
    expect(button('Switch off')).toBeTruthy();
  });

  it('copies the link, and says so when that is not possible', async () => {
    const writeText = vi.fn<(words: string) => Promise<void>>(() => Promise.resolve());
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText } });
    answers[SEE] = page(IS_ON);
    await open('/practice');
    await press('Copy the link');
    expect(writeText).toHaveBeenCalledWith(`https://${START}invented-clinic`);
    expect(text()).toContain('The link is copied.');
    writeText.mockRejectedValueOnce(new Error('refused'));
    await press('Copy the link');
    expect(text()).toContain("The link couldn't be copied.");
    expect(text()).not.toContain('The link is copied.');
  });

  /** WHO: the Super Admin sees it and changes nothing. */
  it('has no buttons for the Super Admin who helps there', async () => {
    keepHelp({ entry: '0190c1a0-0000-7000-8000-00000000000e', name: NAME });
    answers['GET session'] = session('SUPER_ADMIN', {
      helped: { practice: PRACTICE, name: NAME, endsInSeconds: 3600, suspended: false },
      timeZone: 'Australia/Sydney',
    });
    const first = await open('/practice');
    expect(text()).toContain('Only a Practice Admin can switch it on.');
    expect(button('Switch on')).toBeNull();
    first.unmount();

    answers[SEE] = page(IS_ON);
    await open('/practice');
    expect(text()).toContain('The page is on.');
    expect(button('Switch off')).toBeNull();
  });
});

describe('the checklist', () => {
  const OTHER = '0190c1a0-0000-7000-8000-000000000002';
  const helping = (practice: string, name: string) =>
    session('SUPER_ADMIN', {
      helped: { practice, name, endsInSeconds: 3600, suspended: false },
      timeZone: 'Australia/Sydney',
    });

  it('says nothing about the public page before it is known, or when it is not', async () => {
    const look = later(SEE);
    const first = await open('/practice');
    expect(badge()).toBeUndefined();
    await look(page(IS_ON));
    expect(badge()).toBe('On');
    first.unmount();
    answers[SEE] = unreachable;
    await open('/practice');
    expect(badge()).toBeUndefined();
  });

  it('says nothing of one practice about the next one', async () => {
    keepHelp({ entry: '0190c1a0-0000-7000-8000-00000000000e', name: NAME });
    answers['GET session'] = helping(PRACTICE, NAME);
    answers[SEE] = page(IS_ON);
    await open('/practice');
    expect(badge()).toBe('On');
    // The same screen goes on with another practice, whose page isn't known yet.
    answers['GET session'] = helping(OTHER, 'Another Clinic');
    answers[`GET practices/${OTHER}/details`] = details(1);
    const look = later(`GET practices/${OTHER}/public-page`);
    fireEvent(window, new Event('focus'));
    await pass(0);
    await pass(60_000);
    expect(text()).toContain('Another Clinic');
    expect(badge()).toBeUndefined();
    await look(page(NEW));
    expect(badge()).toBe('Optional');
  });
});

describe('the poster', () => {
  const poster = () => screen.getByRole('article', { name: 'The poster' });

  it('has what visitors see, the code and the newest address', async () => {
    const print = vi.fn();
    vi.stubGlobal('print', print);
    answers[SEE] = page(IS_ON, {
      now: { name: 'Another Clinic', phone: '0255509999' },
      addresses: [addressOf('the-newer-one', false), addressOf('invented-clinic')],
    });
    await open('/practice/poster');
    expect(heading()).toBe('Poster for the public page');
    expect(poster().textContent).toBe(
      `${NAME}Ask for your medical record from your old practiceScan the code with your phone, or type this address:${START}the-newer-oneCan't use the page? Phone us on (02) 5550 1234.`,
    );
    expect(within(poster()).getByRole('img', { name: 'QR code for the public page' })).toBeTruthy();
    await press('Print the poster');
    expect(print).toHaveBeenCalledOnce();
  });

  it.each([
    ['off', IS_OFF],
    ['never on', NEW],
    ['closed by the server', { ...IS_ON, available: false }],
  ])('does not exist while the page is %s', async (_, now) => {
    answers[SEE] = page(now);
    await open('/practice/poster');
    expect(text()).toContain("There is no poster, because the public page isn't on.");
    expect(screen.queryByRole('article')).toBeNull();
    expect(button('Print the poster')).toBeNull();
  });

  it('is printed without the bar of somebody who helps', async () => {
    keepHelp({ entry: '0190c1a0-0000-7000-8000-00000000000e', name: NAME });
    answers['GET session'] = session('SUPER_ADMIN', {
      helped: { practice: PRACTICE, name: NAME, endsInSeconds: 3600, suspended: false },
      timeZone: 'Australia/Sydney',
    });
    answers[SEE] = page(IS_ON);
    const bar = () => screen.getByRole('region', { name: 'Acting in a practice' }).className;
    const first = await open('/practice/poster');
    expect(poster()).toBeTruthy();
    expect(bar()).toContain('print:hidden');
    first.unmount();
    await open('/practice');
    expect(bar()).not.toContain('print:hidden');
  });

  it('is not for Staff', async () => {
    answers['GET session'] = session('STAFF');
    answers[`GET practices/${PRACTICE}`] = () =>
      Response.json({
        name: NAME,
        check: { version: 1, checked: true, stopped: false, changed: [] },
      });
    await open('/practice/poster');
    expect(heading()).toBe('Home');
    expect(times(SEE)).toBe(0);
  });
});

describe('the public page of a practice for the Super Admin', () => {
  const ADDRESS = `/public-pages/${PRACTICE}`;
  beforeEach(() => {
    answers['GET session'] = session('SUPER_ADMIN');
    answers[ALL] = page(IS_ON);
  });

  /** CHANGE. */
  it('gets another address beside the first one, and nothing else can be done', async () => {
    await open(ADDRESS);
    expect(heading()).toBe('Public page of a practice');
    expect(text()).toContain(NAME);
    expect(button('Switch off')).toBeNull();
    type(' new-name ');
    const both = [addressOf('new-name', false), addressOf('invented-clinic')];
    answers[ADD] = page(IS_ON, { addresses: both });
    fireEvent.submit(field());
    await pass(0);
    expect(focused()).toBe('Take this address for good?');
    expect(text()).toContain(`${START}new-name`);
    await press('No, choose another one');
    expect(document.activeElement).toBe(field());
    await press('Add the address');
    expect(times(ADD)).toBe(0);
    await press('Yes, add it');
    expect(bodyOf(ADD)).toEqual({ address: ' new-name ' });
    expect(focused()).toBe('new-name leads to the page now.');
    expect(field().value).toBe('');
    const items = screen.getAllByRole('listitem').map((one) => one.textContent);
    expect(items).toHaveLength(2);
    expect(items[0]).toMatch(/^new-nameAdded by FilesAcross, /);
    expect(items[1]).toMatch(/^invented-clinicChosen by the practice, /);
  });

  it('offers another address when that one can not be used', async () => {
    await open(ADDRESS);
    type('taken');
    answers[ADD] = problem(422, 'address-not-free', { proposal: 'taken-2' });
    await press('Add the address');
    await press('Yes, add it');
    expect(described()).toContain("This address can't be used. You could take taken-2.");
    await press('Take taken-2');
    expect(field().value).toBe('taken-2');
  });

  it.each([
    [problem(409, 'address-opens-page'), 'Nothing was added. This address opens the page already'],
    [
      problem(429, 'address-limit', { nextAt: '2027-01-15T03:29:01.25Z' }),
      'Nothing was changed, because too many addresses were refused',
    ],
  ])('says why an address was not added, and keeps it', async (answer, words) => {
    await open(ADDRESS);
    type('inventedclinic');
    answers[ADD] = answer;
    await press('Add the address');
    await press('Yes, add it');
    expect(focused()).toContain(words);
    expect(field().value).toBe('inventedclinic');
  });

  it('says that it may be out of date when it could not be loaded after a refusal', async () => {
    await open(ADDRESS);
    type('new-name');
    answers[ADD] = problem(409, 'public-page-changed');
    answers[ALL] = unreachable;
    await press('Add the address');
    await press('Yes, add it');
    expect(focused()).toMatch(/^Nothing was changed/);
    expect(text()).toContain("The server didn't answer, so what you see here can be out of date.");
    answers[ALL] = page(IS_OFF);
    await press('Try again');
    expect(text()).not.toContain('out of date');
    expect(text()).toContain('The page is off.');
  });

  it('adds nothing where the server has them closed', async () => {
    answers[ALL] = page(IS_ON, { available: false });
    await open(ADDRESS);
    expect(text()).toContain("Public pages aren't available yet.");
    expect(text()).toContain('The page is on.');
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    expect(screen.queryByLabelText(LABEL)).toBeNull();
    expect(button('Add the address')).toBeNull();
  });

  it('can not choose the first address for the practice', async () => {
    answers[ALL] = page(NEW);
    await open(ADDRESS);
    expect(text()).toContain('The practice has never switched its page on.');
    expect(screen.queryByLabelText(LABEL)).toBeNull();
  });

  it('says that the practice is not there, or that no answer came', async () => {
    answers[ALL] = problem(404, 'not-found');
    const first = await open(ADDRESS);
    expect(screen.getAllByRole('alert').map((one) => one.textContent)).not.toEqual(['']);
    expect(button('Try again')).toBeNull();
    first.unmount();
    answers[ALL] = unreachable;
    await open(ADDRESS);
    answers[ALL] = page(IS_ON);
    await press('Try again');
    expect(text()).toContain('The page is on.');
  });
});
