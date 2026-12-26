import { expect, it } from 'vitest';
import { knownProblems } from './known-problems.mjs';

/** @param {string} [score] */
const withScore = (score) => ({
  results: [
    {
      packages: [
        {
          package: { name: 'invented', version: '1.0.0' },
          groups: [{ ids: ['X-1'], ...(score === undefined ? {} : { max_severity: score }) }],
        },
      ],
    },
  ],
});

it.each(['7.0', '9.8', '10.0', '', undefined, 'strange'])('severity %j blocks', (score) => {
  expect(knownProblems(withScore(score))).toMatchObject([{ serious: true }]);
});

it.each(['0.0', '3.1', '6.9'])('severity %j is only a note', (score) => {
  expect(knownProblems(withScore(score))).toMatchObject([{ serious: false }]);
});

it('nothing found is nothing to report', () => {
  expect(knownProblems({ results: [] })).toEqual([]);
  expect(knownProblems({ results: null })).toEqual([]);
});
