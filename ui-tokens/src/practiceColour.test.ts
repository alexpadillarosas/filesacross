import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { contrast, readTokens, TEXT_PAIRS, type Shades } from './contrast';
import { asColour, OUR_COLOUR, practiceColours, shadesOf } from './practiceColour';

const tokens = readTokens(readFileSync(new URL('./tokens.css', import.meta.url), 'utf8'));

/** The lowest contrast of any text that uses a shade of this colour, in both modes. */
function lowest(colour: string): number {
  const shades = new Map<string, Shades>([...tokens, ...Object.entries(shadesOf(colour))]);
  const pairs = TEXT_PAIRS.filter((pair) => pair.some((role) => role.startsWith('act')));
  expect(pairs.length).toBeGreaterThan(3);
  return Math.min(
    ...(['light', 'dark'] as const).flatMap((mode) =>
      pairs.map(([text, background]) =>
        contrast(shades.get(text)?.[mode] ?? '', shades.get(background)?.[mode] ?? ''),
      ),
    ),
  );
}

describe('the colour of a practice', () => {
  /** LOW_CONTRAST. */
  it.each([
    ['yellow', '#ffff00'],
    ['white', '#ffffff'],
    ['a middle grey', '#808080'],
    ['black', '#000000'],
  ])('can be read when it is %s', (_, colour) => {
    expect(lowest(colour)).toBeGreaterThanOrEqual(4.5);
  });

  it('can be read whatever it is', () => {
    const parts = ['00', '33', '66', '99', 'cc', 'ff'];
    for (const red of parts) {
      for (const green of parts) {
        for (const blue of parts) {
          const colour = `#${red}${green}${blue}`;
          expect(lowest(colour), colour).toBeGreaterThanOrEqual(4.5);
        }
      }
    }
  });

  it('stays as it is where it can be read already', () => {
    expect(OUR_COLOUR).toBe(tokens.get('act')?.light);
    expect(shadesOf(OUR_COLOUR).act.light).toBe(OUR_COLOUR);
    expect(shadesOf('#ffff00').act.dark).toBe('#ffff00');
    expect(shadesOf('#ffff00').act.light).not.toBe('#ffff00');
  });

  it('keeps its hue when it is made darker', () => {
    const light = shadesOf('#ff0000').act.light;
    expect(light).toMatch(/^#[\da-f]{2}0000$/);
  });

  it('is given for both modes', () => {
    const { act, act2 } = shadesOf('#808080');
    expect(practiceColours('#808080')).toEqual({
      '--act': `light-dark(${act.light}, ${act.dark})`,
      '--act2': `light-dark(${act2.light}, ${act2.dark})`,
    });
  });
});

describe('a typed colour', () => {
  it.each(['#5b3cc4', '5B3CC4', ' # 5b3cc4\u00a0', '\u200b\uff03\uff15b3cc4'])(
    'is read however it is written: %s',
    (typed) => {
      expect(asColour(typed)).toBe('#5b3cc4');
    },
  );

  it.each(['', '#', '#fff', '#5b3cc', '#5b3cc4ff', '##5b3cc4', 'purple'])(
    'is nothing until it is complete: %s',
    (typed) => {
      expect(asColour(typed)).toBeUndefined();
    },
  );
});
