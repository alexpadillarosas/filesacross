import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import '../../i18n';
import { StatusPage } from './StatusPage';

const running = () => Response.json({ status: 'running' });
const problem = () =>
  Response.json(
    { type: 'about:blank', status: 503, code: 'database-unavailable' },
    { status: 503, headers: { 'Content-Type': 'application/problem+json' } },
  );

// The API client keeps the "fetch" that exists when it is first loaded.
const server = vi.hoisted(() => {
  const answer = vi.fn<(request: Request) => Promise<Response>>();
  vi.stubGlobal('fetch', answer);
  return answer;
});
const shown = () => screen.getByRole('status').textContent;
const pass = (milliseconds: number) => act(() => vi.advanceTimersByTimeAsync(milliseconds));

describe('the status page', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    cleanup();
    server.mockReset();
    vi.useRealTimers();
  });

  it('shows the product name, and "checking" until there is an answer', async () => {
    server.mockReturnValue(new Promise(() => undefined));
    render(<StatusPage />);
    await pass(1000);

    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('FilesAcross');
    expect(shown()).toBe('Checking the system');
  });

  it('says that the system is running only when the server says so', async () => {
    server.mockImplementation(() => Promise.resolve(running()));
    render(<StatusPage />);
    await pass(0);

    expect(shown()).toBe('The system is running');
    expect(server.mock.calls[0]?.[0].url).toMatch(/^http:\/\/app\.localhost\/api\/\w+\/status$/);
  });

  it.each([
    ['the database is down', () => Promise.resolve(problem())],
    ['the server is unreachable', () => Promise.reject(new TypeError('failed'))],
    ['the proxy answers instead', () => Promise.resolve(new Response('Bad', { status: 502 }))],
    ['a page comes back', () => Promise.resolve(new Response('<html></html>'))],
    ['the answer is empty', () => Promise.resolve(new Response(null, { status: 204 }))],
    ['the status is unknown', () => Promise.resolve(Response.json({ status: 'stopping' }))],
  ])('says that there is a problem when %s', async (_, answer) => {
    server.mockImplementation(answer);
    render(<StatusPage />);
    await pass(0);

    expect(shown()).toMatch(/^There is a problem/);
  });

  it('notices a problem and its end by itself', async () => {
    server.mockImplementation(() => Promise.resolve(running()));
    render(<StatusPage />);
    await pass(0);
    server.mockImplementation(() => Promise.resolve(problem()));
    await pass(3000);
    expect(shown()).toMatch(/^There is a problem/);

    server.mockImplementation(() => Promise.resolve(running()));
    await pass(3000);
    expect(shown()).toBe('The system is running');
  });

  it('stops asking once it is closed', async () => {
    server.mockImplementation(() => Promise.resolve(running()));
    const { unmount } = render(<StatusPage />);
    await pass(0);
    unmount();
    await pass(60_000);

    expect(server).toHaveBeenCalledTimes(1);
  });
});
