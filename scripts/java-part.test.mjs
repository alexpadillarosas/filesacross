import { describe, expect, it } from 'vitest';
import { classesIn, share } from './java-part.mjs';

describe('the parts of the server tests', () => {
  const classes = classesIn('server/src/test/java');

  it.each([1, 2, 8])('hold every class exactly once when there are %i', (parts) => {
    const shared = share(classes, parts);
    expect(shared).toHaveLength(parts);
    expect(shared.flat().sort()).toEqual(classes.map(({ name }) => name).sort());
    expect(new Set(shared.flat()).size).toBe(classes.length);
    expect(shared.every((names) => names.length > 0)).toBe(true);
  });

  it('give a long class to the part that has the least', () => {
    const invented = [
      { name: 'Small', lines: 2 },
      { name: 'Large', lines: 9 },
      { name: 'Middle', lines: 5 },
    ];
    expect(share(invented, 2)).toEqual([['Large'], ['Middle', 'Small']]);
  });
});
