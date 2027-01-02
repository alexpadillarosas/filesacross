import { describe, expect, it } from 'vitest';
import { portOf, readOrigin } from './origin';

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
    'https://app.filesacross.com:8443',
    'https://app.localhost',
    'https://localhost',
    'https://127.0.0.1',
    'https://[::1]',
    'https://app.example.com',
    'https://app.filesacross.test',
    'https://app.localhost.',
    'https://app.filesacross.com.',
    'https://APP.filesacross.com',
  ])('stops a production build at %s, without repeating it', (value) => {
    expect(() => read(value)).toThrow(/^SOME_ORIGIN must be a public https address/);
    expect(() => read(value)).not.toThrow(value);
    expect(read(value, false)).toBe(value);
  });

  it.each([
    'not an address',
    'app.filesacross.com',
    'https://',
    'https://app.filesacross.com/',
    'https://app.filesacross.com/path',
    'ftp://app.filesacross.com',
    'https://app.filesacross.com:port',
  ])('stops every build when malformed: %s', (value) => {
    for (const production of [true, false]) {
      expect(() => read(value, production)).toThrow(/^SOME_ORIGIN must be a web address/);
      expect(() => read(value, production)).not.toThrow(value);
    }
  });

  it('has a port, written or not', () => {
    expect(portOf('http://app.localhost:15173')).toBe(15173);
    expect(portOf('http://app.localhost')).toBe(80);
    expect(portOf('https://app.localhost')).toBe(443);
  });
});
