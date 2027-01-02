import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { isUnder18 } from './under18';

beforeEach(() => {
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});

it.each([
  ['2008-12-27', true],
  ['2008-12-26', false],
  ['2026-12-26', true],
  ['2026-12-27', false],
  ['1961-04-23', false],
  ['2020-02-30', false],
  ['2020-13-01', false],
  ['23/4/2020', false],
  ['', false],
])('on 26 December 2026, %s is under 18: %s', (born, is) => {
  vi.setSystemTime('2026-12-26T01:00:00Z');
  expect(isUnder18(born, 'Australia/Sydney')).toBe(is);
});

it('counts the days of the practice', () => {
  vi.setSystemTime('2026-12-26T13:30:00Z');
  expect(isUnder18('2008-12-27', 'Australia/Sydney')).toBe(false);
  expect(isUnder18('2008-12-27', 'Australia/Perth')).toBe(true);
});

it('lets whoever was born on 29 February wait until 1 March', () => {
  vi.setSystemTime('2026-02-28T02:00:00Z');
  expect(isUnder18('2008-02-29', 'Australia/Sydney')).toBe(true);
  vi.setSystemTime('2026-03-01T02:00:00Z');
  expect(isUnder18('2008-02-29', 'Australia/Sydney')).toBe(false);
});
