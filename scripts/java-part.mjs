/**
 * Names the test classes of the server for one part of several, separated by commas. Every class is
 * in exactly one part. Long files come first, each to the part that has the least so far.
 *   node scripts/java-part.mjs <part, from 1> <parts>
 */
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/**
 * @param {{ name: string, lines: number }[]} classes
 * @param {number} parts
 * @returns {string[][]}
 */
export function share(classes, parts) {
  const all = Array.from({ length: parts }, () => ({
    lines: 0,
    /** @type {string[]} */
    names: [],
  }));
  const longestFirst = [...classes].sort((a, b) => b.lines - a.lines || (a.name < b.name ? -1 : 1));
  for (const { name, lines } of longestFirst) {
    const least = all.reduce((a, b) => (b.lines < a.lines ? b : a));
    least.lines += lines;
    least.names.push(name);
  }
  return all.map(({ names }) => names);
}

/**
 * With their packages, because two can have the same name.
 * @param {string} folder
 */
export const classesIn = (folder) =>
  readdirSync(folder, { recursive: true, encoding: 'utf8' })
    .filter((file) => file.endsWith('Test.java'))
    .map((file) => ({ file, text: readFileSync(join(folder, file), 'utf8') }))
    // ServerTest is only the mark of such a class.
    .filter(({ text }) => !text.includes('@interface'))
    .map(({ file, text }) => ({
      name: file.slice(0, -'.java'.length).replaceAll('/', '.'),
      lines: text.split('\n').length,
    }));

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const part = Number(process.argv[2]);
  const parts = Number(process.argv[3]);
  const names = Number.isInteger(parts) ? share(classesIn('server/src/test/java'), parts) : [];
  const own = names[part - 1];
  if (!own?.length) {
    throw new Error('Say which part, and of how many.');
  }
  console.log(own.join(','));
}
