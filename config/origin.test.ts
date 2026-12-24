import { describe, expect, it } from 'vitest';
import { readOrigin } from './origin';

const read = (value: string | undefined, production = true) =>
  readOrigin('SOME_ORIGIN', { SOME_ORIGIN: value }, production);

describe('the address of an app', () => {
  it('is accepted when public', () => {
    expect(read('https://app.filesacross.com')).toBe('https://app.filesacross.com');
  });

  it.each([undefined, '', '  '])('stops every build when missing (%j)', (value) => {
    expect(() => read(value)).toThrow('SOME_ORIGIN is missing');
    expect(() => read(value, false)).toThrow('SOME_ORIGIN is missing');
  });

  it.each([
    'http://app.filesacross.com',
    'https://app.filesacross.com/',
    'https://app.filesacross.com:8443',
    'https://app.localhost',
    'https://localhost',
    'https://127.0.0.1',
    'https://[::1]',
    'https://app.example.com',
    'https://app.filesacross.test',
    'not an address',
  ])('stops a production build at %s, without repeating it', (value) => {
    expect(() => read(value)).toThrow(/^SOME_ORIGIN must be a public https address/);
    expect(() => read(value)).not.toThrow(value);
    expect(read(value, false)).toBe(value);
  });
});
