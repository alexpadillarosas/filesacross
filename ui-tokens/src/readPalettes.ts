/** Only for tests: the palettes as the style sheets have them, and what is hard to see in them. */
import { contrast, READABLE, readTokens, TEXT_PAIRS, type Shades } from './contrast';
import { LAVENDER } from './palettes';

/**
 * What isn't text on its background, by role: the edge of a field, a list or a picture, and the
 * filling of a radio button or tick that is on. The lines of cards only divide, and nobody needs
 * them to use a page.
 */
export const EDGE_PAIRS = [
  ['soft', 'paper'],
  ['act', 'paper'],
] as const;

/** The least that such a thing needs (WCAG 2.2 AA, 1.4.11). */
export const VISIBLE = 3;

/**
 * Each rule of a style sheet that gives colours to roles, by the name of its palette. The one
 * without a name is Lavender, which every page starts with.
 */
function rolesByPalette(css: string): Map<string, Map<string, Shades>> {
  const palettes = new Map<string, Map<string, Shades>>();
  for (const rule of css.replace(/\/\*[\s\S]*?\*\//g, '').split('}')) {
    const start = rule.lastIndexOf('{');
    const name = /\[data-palette="([\w-]+)"\]/.exec(rule.slice(0, start))?.[1] ?? LAVENDER;
    const roles = readTokens(rule.slice(start));
    if (roles.size > 0) {
      palettes.set(name, new Map([...(palettes.get(name) ?? []), ...roles]));
    }
  }
  return palettes;
}

/** The names of all palettes in the text of CSS files. */
export const paletteNames = (css: string): string[] => [...rolesByPalette(css).keys()];

/** The roles that a palette gives a colour of its own. */
export const rolesOf = (css: string, palette: string): Map<string, Shades> =>
  rolesByPalette(css).get(palette) ?? new Map<string, Shades>();

/**
 * Every role as a page with this palette shows it, from the text of CSS files. What a palette doesn't
 * name is as in Lavender. Other palettes in the same text never change the result.
 */
export const readPalette = (css: string, palette: string): Map<string, Shades> =>
  new Map([...rolesOf(css, LAVENDER), ...rolesOf(css, palette)]);

const REQUIRED = [
  ...TEXT_PAIRS.map((pair) => ({ pair, least: READABLE })),
  ...EDGE_PAIRS.map((pair) => ({ pair, least: VISIBLE })),
];

/** Everything that is hard to read or to see, in any palette and mode of these CSS files. */
export const unreadable = (css: string): string[] =>
  paletteNames(css).flatMap((palette) => {
    const tokens = readPalette(css, palette);
    return (['light', 'dark'] as const).flatMap((mode) =>
      REQUIRED.filter(
        ({ pair: [one, background], least }) =>
          // Without a colour there is no contrast either.
          !(contrast(tokens.get(one)?.[mode] ?? '', tokens.get(background)?.[mode] ?? '') >= least),
      ).map(
        ({ pair: [one, background], least }) =>
          `${palette}, ${mode}: ${one} on ${background}, ${String(least)}`,
      ),
    );
  });

/**
 * The palettes whose rules are in the text of finished files, however they were made smaller. Only
 * palettes.css has such a rule: the code that chooses a palette never writes one.
 */
export const palettesIn = (text: string): string[] =>
  [...text.matchAll(/\[data-palette=["']?([\w-]+)["']?\]\s*\{\s*--/g)].map(([, name = '']) => name);
