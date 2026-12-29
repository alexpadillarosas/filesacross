import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { readReference } from './reference';

/** The server has the same list, in ReferencesTest. The tests run in the main folder of the project. */
const CASES = readFileSync('transfers/src/test/resources/references.properties', 'utf8')
  .split('\n')
  .filter((line) => line !== '' && !line.startsWith('#'))
  .map((line) => {
    const place = line.indexOf('=');
    const typed: unknown = JSON.parse(`"${line.slice(place + 1)}"`);
    return { kind: line.slice(0, line.indexOf('.')), typed: String(typed) };
  });
const cases = (kind: string) => CASES.filter((one) => one.kind === kind).map((one) => one.typed);

describe('a reference', () => {
  it('is read however it was typed or pasted', () => {
    expect(cases('right').length).toBeGreaterThan(10);
    for (const typed of cases('right')) {
      expect(readReference(typed), JSON.stringify(typed)).toBe('7KQ-4TX');
    }
  });

  it('is nothing else, and is never guessed', () => {
    expect(cases('wrong').length).toBeGreaterThan(10);
    for (const typed of cases('wrong')) {
      expect(readReference(typed), JSON.stringify(typed)).toBeUndefined();
    }
  });
});
