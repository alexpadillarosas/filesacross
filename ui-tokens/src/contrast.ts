/** Text on background, by role. Add a pair here before a screen uses it. */
export const TEXT_PAIRS = [
  ['ink', 'paper'],
  ['ink', 'sea'],
  ['ink', 'sea2'],
  ['ink', 'land'],
  ['soft', 'paper'],
  ['soft', 'sea'],
  ['act', 'paper'],
  ['act2', 'paper'],
  ['on', 'act'],
  ['on', 'act2'],
  ['need', 'needbg'],
  ['need', 'paper'],
  ['ok', 'okbg'],
  ['ok', 'paper'],
  // A QR code, for a camera.
  ['code', 'codebg'],
] as const;

/** The least that text needs on its background (WCAG 2.2 AA, Q-27). */
export const READABLE = 4.5;

export interface Shades {
  light: string;
  dark: string;
}

/** Reads the roles from the text of a CSS file. */
export function readTokens(css: string): Map<string, Shades> {
  const tokens = new Map<string, Shades>();
  const role = /--([\w-]+):\s*light-dark\(\s*(#[\da-f]{6})\s*,\s*(#[\da-f]{6})\s*\)/gi;
  for (const [, name = '', light = '', dark = ''] of css.matchAll(role)) {
    tokens.set(name, { light, dark });
  }
  return tokens;
}

/** The contrast ratio of WCAG 2.2, from 1 to 21. */
export function contrast(one: string, other: string): number {
  const [lighter = 0, darker = 0] = [luminance(one), luminance(other)].sort((a, b) => b - a);
  return (lighter + 0.05) / (darker + 0.05);
}

function luminance(colour: string): number {
  const [red = 0, green = 0, blue = 0] = [1, 3, 5].map((start) => {
    const part = Number.parseInt(colour.slice(start, start + 2), 16) / 255;
    return part <= 0.04045 ? part / 12.92 : ((part + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
}
