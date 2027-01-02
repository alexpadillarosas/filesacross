import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { palettesIn } from '../ui-tokens/src/readPalettes';

/** The palettes that the finished files in a folder have, with how many files were read. */
export function builtPalettes(folder: string): { files: number; palettes: string[] } {
  const files = readdirSync(folder, { recursive: true, encoding: 'utf8' }).filter((name) =>
    /\.(html|css|js)$/.test(name),
  );
  const found = files.flatMap((name) => palettesIn(readFileSync(join(folder, name), 'utf8')));
  return { files: files.length, palettes: [...new Set(found)].sort() };
}
