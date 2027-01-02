/**
 * The palettes of the staff screens. The colours of Lavender are in tokens.css, and those of
 * the others in palettes.css, which only staff-app loads.
 */
export const LAVENDER = 'lavender';

/** Standard and vivid are only headings of the list. */
export const LOOKS = {
  standard: ['blue', 'white', 'eucalyptus', LAVENDER, 'sunset', 'sea'],
  vivid: ['lagoon', 'mango', 'flamingo'],
} as const;
export type Look = keyof typeof LOOKS;
export type Palette = (typeof LOOKS)[Look][number];

export const PALETTES: readonly Palette[] = [...LOOKS.standard, ...LOOKS.vivid];

/** Changes the whole page at once, in the mode that it has. */
export function showPalette(palette: Palette): void {
  if (palette === LAVENDER) {
    delete document.documentElement.dataset.palette;
  } else {
    document.documentElement.dataset.palette = palette;
  }
}
