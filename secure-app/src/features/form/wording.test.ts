import { createHash } from 'node:crypto';
import { expect, it } from 'vitest';
import words from '../../i18n/en-AU.json';
import { WORDING_VERSION } from './wording';

/** What each version said. A line here never changes, because somebody may have signed those words. */
const VERSIONS: Record<number, string> = {
  1: '75a9b8e8bcd7ff47143b4b39bfa2ed4805f3e512837f03d9202188cd9d2a5772',
};

it('has another version when a word of the form changes', () => {
  const now = createHash('sha256').update(JSON.stringify(words.wording)).digest('hex');
  expect(
    VERSIONS[WORDING_VERSION],
    `Raise WORDING_VERSION, and add the new version here with ${now}`,
  ).toBe(now);
  expect(Object.keys(VERSIONS).at(-1)).toBe(String(WORDING_VERSION));
});
