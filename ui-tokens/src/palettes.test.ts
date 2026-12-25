import { globSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { contrast, TEXT_PAIRS } from './contrast';
import { PALETTES } from './palettes';
import {
  EDGE_PAIRS,
  paletteNames,
  palettesIn,
  readPalette,
  rolesOf,
  unreadable,
  VISIBLE,
} from './readPalettes';

const read = (file: string) => readFileSync(new URL(file, import.meta.url), 'utf8');
const lavender = read('./tokens.css');
const others = read('./palettes.css');
const all = `${lavender}\n${others}`;

/** Never in a palette: a status has the same colour everywhere, and a camera must read a QR code. */
const FIXED = ['need', 'needbg', 'ok', 'okbg', 'code', 'codebg'];

describe('the palettes', () => {
  it('are nine, each with its colours', () => {
    expect(PALETTES).toHaveLength(9);
    expect(paletteNames(all).sort()).toEqual([...PALETTES].sort());
    expect(paletteNames(lavender)).toEqual(['lavender']);
    expect(paletteNames(others)).not.toContain('lavender');
  });

  it('are all read, so no colour escapes the check', () => {
    const read = paletteNames(others).map((name) => rolesOf(others, name).size);
    expect(read.reduce((sum, count) => sum + count, 0)).toBe(others.match(/^\s*--/gm)?.length);
  });

  /** STATUS. */
  it.each(PALETTES)('%s has its own colour for every role, and never one for a status', (name) => {
    const changing = [...rolesOf(lavender, 'lavender').keys()].filter(
      (role) => !FIXED.includes(role),
    );
    expect([...rolesOf(all, name).keys()].filter((role) => !FIXED.includes(role)).sort()).toEqual(
      changing.sort(),
    );
    for (const role of FIXED) {
      expect(readPalette(all, name).get(role)).toEqual(rolesOf(lavender, 'lavender').get(role));
    }
    if (name !== 'lavender') {
      expect([...rolesOf(others, name).keys()].filter((role) => FIXED.includes(role))).toEqual([]);
    }
  });

  it('never change Lavender, also in the same text and before it', () => {
    const alone = readPalette(lavender, 'lavender');
    expect(readPalette(all, 'lavender')).toEqual(alone);
    expect(readPalette(`${others}\n${lavender}`, 'lavender')).toEqual(alone);
    expect(readPalette(all, 'sea')).not.toEqual(alone);
  });
});

/** CONTRAST. */
describe('every text in all 18 combinations', () => {
  const combinations = PALETTES.flatMap((name) => [
    [name, 'light'] as const,
    [name, 'dark'] as const,
  ]);

  it.each(combinations)('can be read in %s, %s', (name, mode) => {
    const tokens = readPalette(all, name);
    for (const [text, background] of TEXT_PAIRS) {
      const ratio = contrast(tokens.get(text)?.[mode] ?? '', tokens.get(background)?.[mode] ?? '');
      expect(ratio, `${text} on ${background}`).toBeGreaterThanOrEqual(4.5);
    }
  });

  it.each(combinations)('is beside edges that can be seen in %s, %s', (name, mode) => {
    const tokens = readPalette(all, name);
    for (const [edge, background] of EDGE_PAIRS) {
      const ratio = contrast(tokens.get(edge)?.[mode] ?? '', tokens.get(background)?.[mode] ?? '');
      expect(ratio, `${edge} beside ${background}`).toBeGreaterThanOrEqual(VISIBLE);
    }
  });

  it('is what the check of a style sheet says too', () => {
    expect(combinations).toHaveLength(18);
    expect(unreadable(all)).toEqual([]);
  });

  it('is missed by a bad palette, whichever mode and colour is bad', () => {
    // Pale text on white, only in light.
    const pale = '[data-palette="pale"] { --soft: light-dark(#c8c8c8, #b5acd0); }';
    expect(unreadable(`${all}\n${pale}`)).toEqual([
      'pale, light: soft on paper, 4.5',
      'pale, light: soft on sea, 4.5',
      // The edge of a field too.
      'pale, light: soft on paper, 3',
    ]);
    // A background that is nearly as dark as a status on it, only in dark.
    const middle = '[data-palette="middle"] { --paper: light-dark(#ffffff, #8a7a74); }';
    expect(unreadable(`${all}\n${middle}`)).toContain('middle, dark: need on paper, 4.5');
    expect(unreadable(`${all}\n${middle}`).join()).not.toContain('light');
    // Also when a real one is changed, and when a colour can't be read as one.
    const changed = others.replace('--act: light-dark(#1d4ed8', '--act: light-dark(#8fb4ff');
    expect(unreadable(`${lavender}\n${changed}`)).toEqual([
      'blue, light: act on paper, 4.5',
      'blue, light: on on act, 4.5',
      'blue, light: act on paper, 3',
    ]);
    expect(unreadable(':root { --ink: light-dark(#000000, #ffffff); }')).not.toEqual([]);
  });
});

describe('the search of finished files', () => {
  it('finds every palette, written in any way, and not the code that chooses one', () => {
    const names = PALETTES.filter((name) => name !== 'lavender');
    expect(palettesIn(others).sort()).toEqual([...names].sort());
    expect(palettesIn('a{color:red}[data-palette=mango]{--ink:light-dark(#000,#fff)}')).toEqual([
      'mango',
    ]);
    expect(palettesIn(lavender)).toEqual([]);
    expect(palettesIn('e.dataset.palette=t;`[data-palette=${t}]`;"data-palette":"mango"')).toEqual(
      [],
    );
  });
});

/** OUTSIDE. Their finished files are looked at in e2e/palette.spec.ts and e2e/website.spec.ts. */
describe('the pages for patients, old practices and everybody', () => {
  const files = globSync('{secure-app,website}/**/*.{html,css,ts,tsx,js,json}', {
    exclude: ['**/node_modules/**', '**/dist/**', '**/dist-*/**'],
  });

  it('hold no other palette, and no way to one', () => {
    expect(files.length).toBeGreaterThan(20);
    const found = files.filter((file) =>
      /data-palette|dataset\.palette|ui-tokens\/palettes/.test(readFileSync(file, 'utf8')),
    );
    expect(found).toEqual([]);
    // Nor do they get one with the colours that they load.
    for (const shared of ['./tokens.css', './theme.css']) {
      expect(read(shared)).not.toMatch(/palettes\.css|data-palette/);
    }
  });
});
