import { describe, expect, it } from 'vitest';
import { dayOf, longDate, writtenDate } from './dates';

describe('a day', () => {
  it('is written as people in Australia do', () => {
    expect(writtenDate('1961-04-03')).toBe('3/4/1961');
    expect(writtenDate('2027-12-31')).toBe('31/12/2027');
    expect(longDate('1961-04-03', 'en-AU')).toBe('3 April 1961');
  });

  it.each([
    '3/4/1961',
    '03.04.1961',
    ' 3 - 4 - 1961 ',
    '1961-04-03',
    '3 4 1961',
    // An en dash, a non-breaking hyphen, a minus sign, and wide characters.
    '3\u20134\u20131961',
    '3\u20114\u20111961',
    '3\u22124\u22121961',
    '\uFF13\uFF0F\uFF14\uFF0F1961',
    '3\u00a04\u200b 1961',
  ])('is the same however it is typed: %s', (typed) => {
    expect(dayOf(typed)).toBe('1961-04-03');
  });

  it('stays as it is when it is none', () => {
    expect(dayOf(' soon ')).toBe('soon');
    expect(dayOf('')).toBe('');
    expect(dayOf('3//4/1961')).toBe('3//4/1961');
    expect(writtenDate('')).toBe('');
  });
});
