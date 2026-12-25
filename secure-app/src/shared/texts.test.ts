import { expect, it } from 'vitest';
import { groupPhone, longDate } from './texts';

it.each([
  ['0255501234', '(02) 5550 1234'],
  ['0491570006', '0491 570 006'],
  ['1300975711', '1300 975 711'],
  ['131450', '13 14 50'],
  ['1', '1'],
])('writes %s as %s', (digits, written) => {
  expect(groupPhone(digits)).toBe(written);
});

it('writes a date as people do, whatever the time zone is', () => {
  expect(longDate('1961-04-03', 'en-AU')).toBe('3 April 1961');
});
