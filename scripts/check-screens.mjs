/**
 * Every screen was opened by a check with axe, in each browser, light and dark: the title of each one
 * in the language files of both apps must be among the headings that e2e/apps.ts noted in this folder.
 *   node scripts/check-screens.mjs <folder>
 */
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** The pattern of the browser's own title, and a line above codes that are copied. */
const NO_SCREENS = ['pageTitle', 'recovery.copyTitle'];
/** Titles whose names don't say so. */
const MORE = ['product', 'setUp.maybeDone'];

/**
 * @typedef {{ [key: string]: string | Texts }} Texts
 */

/**
 * @param {Texts} texts
 * @param {string} [before]
 * @returns {[string, string][]} the key and the words of each title
 */
export function titlesIn(texts, before = '') {
  return Object.entries(texts).flatMap(([name, value]) => {
    const key = before + name;
    if (typeof value === 'object') {
      return titlesIn(value, `${key}.`);
    }
    const isTitle = MORE.includes(key) || (/title/i.test(key) && !NO_SCREENS.includes(key));
    /** @type {[string, string][]} */
    const found = isTitle ? [[key, value]] : [];
    return found;
  });
}

/**
 * A title can hold a name, such as "{{name}} is asking".
 * @param {string} words
 * @param {string} heading
 */
function fits(words, heading) {
  const [first = '', ...parts] = words.split(/\{\{\w+\}\}/);
  if (parts.length === 0) {
    return heading === words;
  }
  const last = parts.join('');
  return (
    parts.length === 1 &&
    heading.length > first.length + last.length &&
    heading.startsWith(first) &&
    heading.endsWith(last)
  );
}

/**
 * @param {string} folder
 * @param {[string, string][]} titles
 * @returns {string[]}
 */
export const missingScreens = (folder, titles) =>
  ['chromium', 'firefox', 'webkit'].flatMap((browser) =>
    ['light', 'dark'].flatMap((mode) => {
      const file = join(folder, `${browser} ${mode}.txt`);
      const seen = existsSync(file) ? readFileSync(file, 'utf8').split('\n') : [];
      return titles
        .filter(([, words]) => !seen.some((one) => fits(words, one)))
        .map(([key, words]) => `${browser}, ${mode}: no check with axe opened "${words}" (${key})`);
    }),
  );

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const titles = ['staff-app', 'secure-app'].flatMap((app) =>
    titlesIn(JSON.parse(readFileSync(`${app}/src/i18n/en-AU.json`, 'utf8'))),
  );
  const missing = missingScreens(process.argv[2] ?? '', titles);
  if (missing.length > 0) {
    console.error(missing.join('\n'));
    process.exit(1);
  }
  console.log(`Each browser opened all ${String(titles.length)} titles, light and dark`);
}
