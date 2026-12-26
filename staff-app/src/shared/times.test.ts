import { describe, expect, it } from 'vitest';
import { dateOf, timeOf } from './times';

/** DAYLIGHT_SAVING: only New South Wales changes its clocks. The tests run in UTC. */
describe('times in the time zone of the practice', () => {
  it.each([
    ['Queensland in January', 'Australia/Brisbane', '2027-01-15T02:05:00Z', '12:05'],
    ['Queensland in July', 'Australia/Brisbane', '2027-07-15T02:05:00Z', '12:05'],
    ['New South Wales in January', 'Australia/Sydney', '2027-01-15T02:05:00Z', '1:05'],
    ['New South Wales in July', 'Australia/Sydney', '2027-07-15T02:05:00Z', '12:05'],
  ])('are right for %s', (_, zone, moment, time) => {
    expect(timeOf(moment, 'en-AU', zone)).toMatch(new RegExp(`^${time}\\spm$`));
  });

  it('can be on the next day', () => {
    expect(dateOf('2027-01-15T13:30:00Z', 'en-AU', 'Australia/Sydney')).toBe('16 January 2027');
    expect(dateOf('2027-01-15T13:30:00Z', 'en-AU', 'Australia/Brisbane')).toBe('15 January 2027');
  });

  it('are those of the computer until the practice has chosen one', () => {
    expect(timeOf(new Date('2027-01-15T02:05:00Z'), 'en-AU', undefined)).toMatch(/^2:05\sam$/);
  });
});
