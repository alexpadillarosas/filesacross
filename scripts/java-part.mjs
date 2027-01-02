/**
 * Names the test classes of the server for one part of several, separated by commas. Every class is
 * in exactly one part. Long files come first, each to the part that has the least so far.
 *   node scripts/java-part.mjs <part, from 1> <parts>
 */
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const [part, parts] = process.argv.slice(2).map(Number);
if (!Number.isInteger(part) || !Number.isInteger(parts) || part < 1 || part > parts) {
  throw new Error('Say which part, and of how many.');
}
const tests = 'server/src/test/java';
const classes = readdirSync(tests, { recursive: true, encoding: 'utf8' })
  .filter((file) => file.endsWith('Test.java'))
  .map((file) => ({
    // With its package, because two have the same name.
    name: file.slice(0, -'.java'.length).replaceAll('/', '.'),
    lines: readFileSync(join(tests, file), 'utf8').split('\n').length,
  }))
  .sort((a, b) => b.lines - a.lines || (a.name < b.name ? -1 : 1));
const all = Array.from({ length: parts }, () => ({ lines: 0, names: [] }));
for (const { name, lines } of classes) {
  const least = all.reduce((a, b) => (b.lines < a.lines ? b : a));
  least.lines += lines;
  least.names.push(name);
}
console.log(all[part - 1].names.join(','));
