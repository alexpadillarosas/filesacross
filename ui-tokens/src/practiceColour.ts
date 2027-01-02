import { contrast, READABLE, readTokens, TEXT_PAIRS, type Shades } from './contrast';
import css from './tokens.css?raw';

/** How much further the shade for a pointer over a button goes. */
const FURTHER = 0.25;
const STEPS = 100;

/** Towards which end a colour goes until it can be read: darker on light, and lighter on dark. */
const ENDS = { light: '#000000', dark: '#ffffff' } as const;
type Mode = keyof typeof ENDS;

/** Lavender, which is all that this file has. Patients see the colour of a practice beside it. */
const TOKENS = readTokens(css);

/** The colour of the product, which is used until a practice has its own. */
export const OUR_COLOUR = shadeOf('act', 'light');

/** Every colour of Lavender for the "style" of an element, whatever palette the page around it has. */
export const LAVENDER_COLOURS: Record<string, string> = Object.fromEntries(
  [...TOKENS].map(([role, { light, dark }]) => [`--${role}`, `light-dark(${light}, ${dark})`]),
);

/** The two roles that take the colour of a practice, for the "style" of an element. */
export type PracticeColours = Record<'--act' | '--act2', string>;

/** With or without "#", as the server reads it. Nothing when it isn't a complete one. */
export function asColour(typed: string): string | undefined {
  const plain = typed
    .normalize('NFKC')
    .replace(/[\s\p{Z}\p{C}]/gu, '')
    .toLowerCase();
  return /^#?[\da-f]{6}$/.test(plain) ? `#${plain.replace('#', '')}` : undefined;
}

/**
 * Whatever colour a practice chose, text and buttons in these shades of it can be read. A colour
 * that can be read already stays as it is.
 */
export function practiceColours(chosen: string): PracticeColours {
  const { act, act2 } = shadesOf(chosen);
  return {
    '--act': `light-dark(${act.light}, ${act.dark})`,
    '--act2': `light-dark(${act2.light}, ${act2.dark})`,
  };
}

export function shadesOf(chosen: string): Record<'act' | 'act2', Shades> {
  const [light, dark] = [readable(chosen, 'light'), readable(chosen, 'dark')];
  return {
    act: { light, dark },
    act2: {
      light: mix(light, ENDS.light, FURTHER),
      dark: mix(dark, ENDS.dark, FURTHER),
    },
  };
}

function readable(chosen: string, mode: Mode): string {
  for (let step = 0; step < STEPS; step++) {
    const shade = mix(chosen, ENDS[mode], step / STEPS);
    if (others(mode).every((other) => contrast(shade, other) >= READABLE)) {
      return shade;
    }
  }
  return ENDS[mode];
}

/** Every colour that "act" stands on, or that stands on it. */
function others(mode: Mode): string[] {
  return TEXT_PAIRS.flatMap(([text, background]) =>
    text === 'act' ? [background] : background === 'act' ? [text] : [],
  ).map((role) => shadeOf(role, mode));
}

function shadeOf(role: string, mode: Mode): string {
  const shades = TOKENS.get(role);
  if (!shades) {
    throw new Error(`There is no role ${role}`);
  }
  return shades[mode];
}

/**
 * @param part of the way from one to the other, from 0 to 1
 */
function mix(one: string, other: string, part: number): string {
  const mixed = [1, 3, 5].map((start) => {
    const [from = 0, to = 0] = [one, other].map((colour) =>
      Number.parseInt(colour.slice(start, start + 2), 16),
    );
    return Math.round(from + (to - from) * part)
      .toString(16)
      .padStart(2, '0');
  });
  return `#${mixed.join('')}`;
}
