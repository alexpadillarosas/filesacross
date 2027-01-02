import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { OpenedRequest } from '../../api/requests';
import '../../i18n';
import words from '../../i18n/en-AU.json';
import { LinkTime } from './LinkTime';

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});

const said = words.linkTime;
const EXTENDED = 'It is the same link';
const time = (more: object = {}) => ({
  ...{ until: '2027-02-22T01:00:00Z', untilDay: '2027-02-22', moves: 0 },
  ...{ extendedTo: '2027-03-24', last: false, onHold: false, why: null },
  ...more,
});
const longer = { until: '2027-03-24T01:00:00Z', untilDay: '2027-03-24', moves: 1 };
/** Only what this part of the page reads. */
const request = (linkTime: object | null = time(), status = 'OPENED') =>
  ({ id: 'one', status, linkTime }) as unknown as OpenedRequest;

const page = (shown: OpenedRequest) => (
  <LinkTime
    practice="one"
    email="ugo@redgum.example"
    request={shown}
    reload={undefined}
    onChanged={() => undefined}
    onSessionChanged={() => undefined}
  />
);
const text = () => document.body.textContent;
const refused = (code: string) => () =>
  Promise.resolve(Response.json({ type: 'about:blank', status: 409, code }, { status: 409 }));

describe('what the last press did', () => {
  beforeEach(() => {
    server.mockImplementation(() => Promise.resolve(new Response(null, { status: 204 })));
  });
  afterEach(() => {
    cleanup();
    server.mockReset();
  });

  async function press(shown = request()) {
    const view = render(page(shown));
    await act(async () => {
      fireEvent.click(screen.getByRole('button'));
      await new Promise((next) => setTimeout(next));
    });
    return (now: OpenedRequest) => {
      view.rerender(page(now));
    };
  }

  it.each([
    ['a colleague gives it more time', request(time({ ...longer, moves: 2 }))],
    ['its end moves', request(time({ ...longer, untilDay: '2027-03-25' }))],
    ['its time is over', request(null, 'CLOSED')],
    ['the files are sent', request(time(longer), 'BEING_CHECKED')],
  ])('is said until %s', async (_, later) => {
    const show = await press();
    expect(text()).toContain(EXTENDED);
    show(request(time(longer)));
    expect(text()).toContain(EXTENDED);
    // Loaded again, and nothing is new.
    show(request(time(longer)));
    expect(text()).toContain(EXTENDED);
    show(later);
    expect(text()).not.toContain(EXTENDED);
  });

  it('is never said of a Request that ended at the same moment', async () => {
    const show = await press();
    show(request(null, 'CLOSED'));
    expect(text()).toBe('');
  });

  it('is said of a refusal until the Request changes again', async () => {
    server.mockImplementation(refused('request-changed'));
    const show = await press();
    const reason = said.refused['request-changed'];
    show(request(time(longer)));
    expect(text()).toContain(reason);
    show(request(time(longer)));
    expect(text()).toContain(reason);
    show(request(time({ ...longer, moves: 2 })));
    expect(text()).not.toContain(reason);
  });

  it('is not asked for again when the Request changed after a lost answer', async () => {
    server.mockImplementation(() => Promise.reject(new TypeError('gone')));
    const show = await press();
    expect(text()).toContain(said.refused.failed);
    show(request(time(longer)));
    expect(text()).not.toContain(said.refused.failed);
  });
});
