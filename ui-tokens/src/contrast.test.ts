import { globSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { contrast, readTokens, TEXT_PAIRS } from './contrast';
import { EDGE_PAIRS } from './readPalettes';

const read = (file: string) => readFileSync(new URL(file, import.meta.url), 'utf8');
const css = read('./tokens.css');
const tokens = readTokens(css);

describe('colour roles', () => {
  it('are all read, so none escapes the check', () => {
    expect(tokens.size).toBe(css.match(/^\s*--/gm)?.length);
    expect(tokens.size).toBeGreaterThan(0);
  });

  it('are all offered to the screens', () => {
    const offered = [...read('./theme.css').matchAll(/--color-(\w+): var\(--(\w+)\)/g)];
    expect(offered.every(([, name, value]) => name === value)).toBe(true);
    expect(offered.map(([, name]) => name).sort()).toEqual([...tokens.keys()].sort());
  });

  it.each(TEXT_PAIRS)('%s on %s can be read in light and dark', (text, background) => {
    for (const mode of ['light', 'dark'] as const) {
      const ratio = contrast(tokens.get(text)?.[mode] ?? '', tokens.get(background)?.[mode] ?? '');
      expect(ratio, mode).toBeGreaterThanOrEqual(4.5);
    }
  });
});

describe('the classes of the screens', () => {
  /** Each text that names colours, also with a condition such as hover:bg-act2. */
  const classes = globSync('{staff-app,secure-app,website}/{index.html,src/**/*.tsx}')
    .filter((file) => !file.includes('.test.'))
    .flatMap((file) => {
      const text = readFileSync(file, 'utf8');
      // The choices inside of `${…}` exclude each other, so each one counts by itself.
      const parts = [...text.matchAll(/'([^'\n]*)'|"([^"\n]*)"/g)].map(
        (found) => found[1] ?? found[2],
      );
      const templates = [...text.matchAll(/`([^`]*)`/g)].map(([, all]) =>
        all?.replace(/\$\{[^}]*\}/g, ' '),
      );
      return [...parts, ...templates].map((one = '') => ({ file, text: one }));
    });
  const names = [...tokens.keys()].sort((a, b) => b.length - a.length).join('|');
  const rolesOf = (kind: string, text: string) =>
    [...text.matchAll(new RegExp(`(?<![\\w-])(?:[\\w-]+:)*${kind}-(${names})(?![\\w-])`, 'g'))].map(
      ([, role = '']) => role,
    );

  it('put text only on a background that it can be read on, in every state', () => {
    const pairs = classes.flatMap(({ file, text }) =>
      rolesOf('bg', text).flatMap((background) =>
        rolesOf('text', text).map((ink) => ({ file, pair: `${ink} on ${background}` })),
      ),
    );
    const known = TEXT_PAIRS.map(([text, background]) => `${text} on ${background}`);

    expect(pairs.map(({ pair }) => pair)).toContain('on on act2');
    expect(pairs.filter(({ pair }) => !known.includes(pair))).toEqual([]);
  });

  it('give every field, list, radio button and tick an edge that can be seen', () => {
    const edges = globSync('{staff-app,secure-app}/src/**/*.tsx')
      .filter((file) => !file.includes('.test.'))
      .flatMap((file) =>
        [
          ...readFileSync(file, 'utf8').matchAll(
            /<(?:input|select|textarea)\s[\s\S]*?className=(?:"([^"]*)"|\{`([^`]*)`\})/g,
          ),
        ].flatMap(([, plain, template]) => {
          const text = plain ?? template ?? '';
          // What has no background of its own stands on the paper of the page.
          const [background = 'paper'] = rolesOf('bg', text);
          return [...rolesOf('border', text), ...rolesOf('accent', text)].map(
            (edge) => `${edge} on ${background}`,
          );
        }),
      );
    // So no pair is checked that no screen has, and none is forgotten.
    expect([...new Set(edges)].sort()).toEqual(
      EDGE_PAIRS.map(([edge, background]) => `${edge} on ${background}`).sort(),
    );
  });

  // A colour that lets others through has another contrast than its role.
  it('never make a colour or a text paler', () => {
    const paler = new RegExp(`opacity-|-(${names})/`);
    expect(classes.filter(({ text }) => paler.test(text))).toEqual([]);
  });
});

describe('contrast', () => {
  it('matches known values and notices a poor pair', () => {
    expect(contrast('#000000', '#ffffff')).toBeCloseTo(21, 5);
    expect(contrast('#767676', '#ffffff')).toBeCloseTo(4.54, 2);
    expect(contrast('#ffff99', '#ffffff')).toBeLessThan(4.5);
  });
});
