import type { Palette } from '@filesacross/ui-tokens/palettes';
import { api } from './client';
import type { components } from './generated/staff';
import type { SaveResult, Stored } from './ownChoice';
import { sessionChanged } from './sessionChanged';

/** "practice" is no palette of its own: it is what somebody has who never chose one. */
export type PaletteChoice = Palette | 'practice';

export interface StoredPalette extends Stored<PaletteChoice> {
  /** What the person sees with this choice. Only the server decides it. */
  shown: Palette;
  /** What the person sees with "practice". */
  start: Palette;
}

type Name = components['schemas']['Palette'];
/** The server writes the same names in capitals. A palette that only one side has isn't built. */
export const paletteOf = (name: Name): Palette => name.toLowerCase() as Lowercase<Name>;
export const nameOfPalette = (palette: Palette): Name =>
  palette.toUpperCase() as Uppercase<Palette>;

export const storedPalette = (
  shown: Name,
  own: Name | null | undefined,
  start: Name,
  version: number,
): StoredPalette => ({
  value: own ? paletteOf(own) : 'practice',
  shown: paletteOf(shown),
  start: paletteOf(start),
  version,
});

/** As saveMode. */
export async function savePalette(
  email: string,
  choice: PaletteChoice,
  version: number,
): Promise<SaveResult<StoredPalette>> {
  const { data, error } = await api.POST('/api/staff/palette', {
    body: { email, version, ...(choice !== 'practice' && { palette: nameOfPalette(choice) }) },
    signal: AbortSignal.timeout(20_000),
  });
  if (data?.palette) {
    return storedPalette(data.palette, data.ownPalette, data.startPalette, data.version);
  }
  if (sessionChanged(error)) {
    return 'session-changed';
  }
  if (error?.code === 'palette-changed') {
    return 'changed';
  }
  throw new Error('No useful answer');
}
