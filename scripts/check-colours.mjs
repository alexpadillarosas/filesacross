/**
 * No page or picture outside ui-tokens holds a colour value (AD-18). ESLint reads the screens and
 * stylelint the style sheets. This reads the rest: HTML and SVG files, and everything in the server's
 * Java code and resources that could become a part of a page.
 */
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { JSDOM } from 'jsdom';
import {
  hasColourInCss,
  hasColouredClass,
  HOLDS_COLOUR,
  isValue,
  MOVES,
  MOVING,
  NAMED,
  STYLED,
} from './colours.mjs';

const FOLDERS = ['staff-app', 'secure-app', 'website'];
const SERVER = ['core', 'transfers', 'server'].map((module) => `${module}/src/main`);

/** In these, #add is a place on the page and not a colour. */
const POINTS_TO = /^(id|for|href|xlink:href|src|aria-(labelledby|describedby|controls))$/;

/**
 * @param {string} text of an HTML or SVG file
 * @returns {string[]} the places with a colour value
 */
export function coloursInPage(text) {
  /** @type {string[]} */
  const found = [];
  /** @param {ParentNode} part */
  const read = (part) => {
    for (const element of part.querySelectorAll('*')) {
      const tag = element.localName;
      for (const { name, value } of element.attributes) {
        const holdsColour =
          HOLDS_COLOUR.test(name) ||
          (tag === 'meta' && name === 'content' && isAboutColour(element)) ||
          (MOVING.test(tag) && MOVES.test(name));
        const isColour =
          hasColouredClass(value) ||
          (name === 'class' && NAMED.test(value)) ||
          (name === 'style' && hasColourInCss(value)) ||
          (!POINTS_TO.test(name) && isValue(value)) ||
          (holdsColour && STYLED.test(value));
        if (isColour) {
          found.push(`<${tag} ${name}="${value}">`);
        }
      }
      if (tag === 'style' && hasColourInCss(element.textContent)) {
        found.push('<style>');
      }
      if (tag === 'template') {
        read(/** @type {HTMLTemplateElement} */ (element).content);
      }
    }
  };
  read(new JSDOM(text).window.document);
  return found;
}

/** @param {Element} meta */
const isAboutColour = (meta) => /color/i.test(meta.getAttribute('name') ?? '');

/** @param {string} text of any kind, such as `fill="red"`, `color: red` or `"theme_color": "red"` */
const hasColourInText = (text) =>
  isValue(text) ||
  hasColouredClass(text) ||
  // The value stays free for the next match, because `style="color: red"` has one in the other.
  [...text.matchAll(/([\w-]+)["']?\s*[:=]\s*["']?(?=([^"'`;{}\n]+))/g)].some(
    ([, name = '', value = '']) => HOLDS_COLOUR.test(name) && STYLED.test(value),
  );

/** @param {string} text */
const coloursInText = (text) => [
  ...text.split('\n').filter(hasColourInText),
  ...coloursInPage(text),
];

/** Texts, letters and comments, so that a sign of one kind isn't taken for another inside of it. */
const JAVA =
  /"""(?:\\[\s\S]|[^\\])*?"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])+'|\/\/.*|\/\*[\s\S]*?\*\//g;

/**
 * @param {string} code
 * @returns {string[]} the texts with a colour value, and the pieces of a page that have one
 */
export function coloursInJava(code) {
  const texts = [...code.matchAll(JAVA)]
    .map(([part]) => part)
    .filter((part) => part.startsWith('"'))
    .map((part) =>
      part
        .replace(/^"""|"""$|^"|"$/g, '')
        .replaceAll('\\n', '\n')
        .replaceAll('\\"', '"'),
    );
  // A page can be put together from several texts.
  return [...texts.filter(hasColourInText), ...coloursInPage(texts.join(''))];
}

/** @param {string} text of a settings file, whose lines with # only explain something */
export const coloursInSettings = (text) => coloursInText(text.replace(/^\s*[#!].*$/gm, ''));

/** @param {string} css */
const coloursInCss = (css) => (hasColourInCss(css) ? ['a colour'] : []);

/**
 * @param {string} project the folder of the repository
 * @returns {string[]}
 */
export function allColours(project) {
  const files = execFileSync(
    'git',
    ['ls-files', '-z', '--cached', '--others', '--exclude-standard', '--', ...FOLDERS, ...SERVER],
    { cwd: project, encoding: 'utf8' },
  )
    .split('\0')
    .filter((file) => file !== '' && existsSync(join(project, file)));
  /** @type {[RegExp, (text: string) => string[]][]} */
  const pages = [
    [/\.(html?|xhtml|svg|qute|ftlh?)$/i, coloursInPage],
    [/\.webmanifest$/i, coloursInText],
  ];
  /** @type {typeof pages} */
  const server = [
    [/\.java$/i, coloursInJava],
    [/\.(properties|ya?ml)$/i, coloursInSettings],
    [/\.css$/i, coloursInCss],
    [/\.(m?js|json|txt)$/i, coloursInText],
  ];
  return files.flatMap((file) => {
    const isServer = SERVER.some((folder) => file.startsWith(`${folder}/`));
    const kind = [...pages, ...(isServer ? server : [])].find(([name]) => name.test(file));
    return (kind?.[1](readFileSync(join(project, file), 'utf8')) ?? []).map(
      (place) => `${file}: ${place.trim().replace(/\s+/g, ' ').slice(0, 200)}`,
    );
  });
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const problems = allColours(process.cwd());
  if (problems.length > 0) {
    console.error(
      ['Colour values belong in ui-tokens. Use a role (AD-18).', ...problems].join('\n'),
    );
    process.exit(1);
  }
  console.log('No page holds a colour value');
}
