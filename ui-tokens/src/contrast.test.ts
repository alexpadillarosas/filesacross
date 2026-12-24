import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { contrast, readTokens, TEXT_PAIRS } from './contrast';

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

describe('contrast', () => {
  it('matches known values and notices a poor pair', () => {
    expect(contrast('#000000', '#ffffff')).toBeCloseTo(21, 5);
    expect(contrast('#767676', '#ffffff')).toBeCloseTo(4.54, 2);
    expect(contrast('#ffff99', '#ffffff')).toBeLessThan(4.5);
  });
});
