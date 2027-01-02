import { expect, it } from 'vitest';
import { findings } from './codeql-problems.mjs';

/**
 * @param {string} score
 * @param {string} level
 */
const result = (score, level) => ({
  runs: [
    {
      tool: {
        driver: {},
        extensions: [{ rules: [{ id: 'x', properties: { 'security-severity': score } }] }],
      },
      results: [{ ruleId: 'x', level }],
    },
  ],
});

it.each([
  ['8.8', 'warning', true],
  ['5.0', 'error', true],
  ['5.0', 'warning', false],
])('a finding of %s and level %s: blocks is %s', (score, level, serious) => {
  expect(findings(result(score, level))).toMatchObject([{ serious }]);
});

it('no finding is nothing to report', () => {
  expect(findings({ runs: [{ tool: { driver: {} } }] })).toEqual([]);
});
