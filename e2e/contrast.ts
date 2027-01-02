import { expect, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { contrast, TEXT_PAIRS } from '../ui-tokens/src/contrast';
import { readPalette } from '../ui-tokens/src/readPalettes';

const CSS = ['tokens.css', 'palettes.css']
  .map((file) => readFileSync(`ui-tokens/src/${file}`, 'utf8'))
  .join('\n');

/** The colour of a role as #rrggbb. */
export const hexOf = (palette: string, role: string, mode: 'light' | 'dark'): string =>
  readPalette(CSS, palette).get(role)?.[mode] ?? '';

/** The colour of a role as a browser writes it. */
export function paletteColour(palette: string, role: string, mode: 'light' | 'dark'): string {
  const value = hexOf(palette, role, mode);
  const parts = [1, 3, 5].map((start) => Number.parseInt(value.slice(start, start + 2), 16));
  return `rgb(${parts.join(', ')})`;
}

interface Text {
  text: string;
  ink: string;
  background: string;
  /** In the preview of the practice's own colour, which has no role. */
  isPreview: boolean;
}

/**
 * Every text that is on the screen now has a contrast of at least 4.5:1, also large ones, and is a
 * pair that ui-tokens names. axe leaves out some texts, such as those of disabled buttons.
 * Placeholders aren't measured. The screens have none. What CSS writes with ::before and ::after,
 * such as the numbers of steps, is measured on the background of its element.
 */
export async function expectReadable(page: Page) {
  const { isDark, palette, texts, wordless } = await page.evaluate(readScreen);
  const mode = isDark ? 'dark' : 'light';
  const tokens = readPalette(CSS, palette);
  const isPair = (one: Text) =>
    TEXT_PAIRS.some(
      ([ink, background]) =>
        tokens.get(ink)?.[mode] === one.ink && tokens.get(background)?.[mode] === one.background,
    );

  expect(texts.length).toBeGreaterThan(0);
  expect(texts.filter(({ ink, background }) => !(contrast(ink, background) >= 4.5))).toEqual([]);
  expect(texts.filter((one) => !one.isPreview && !isPair(one))).toEqual([]);
  expect(wordless, 'Every status needs words').toEqual([]);
}

/** Runs in the browser. */
function readScreen() {
  const root = document.documentElement;
  const scheme = getComputedStyle(root).colorScheme;
  const isDark =
    scheme === 'dark' || (scheme !== 'light' && matchMedia('(prefers-color-scheme: dark)').matches);

  /** As #rrggbb. Anything else, such as a colour that lets others through, stays as it is. */
  const hex = (colour: string) => {
    const parts = /^rgb\((\d+), (\d+), (\d+)\)$/.exec(colour)?.slice(1);
    return parts
      ? `#${parts.map((part) => Number(part).toString(16).padStart(2, '0')).join('')}`
      : colour;
  };
  const isClear = (colour: string) => colour === 'rgba(0, 0, 0, 0)' || colour === 'transparent';
  const backgroundOf = (element: Element) => {
    let found = 'none';
    for (let one: Element | null = element; one; one = one.parentElement) {
      const { backgroundColor, backgroundImage, opacity, filter } = getComputedStyle(one);
      // These change the text also when they belong to something far outside of it.
      if (opacity !== '1' || filter !== 'none') {
        return `opacity ${opacity} filter ${filter}`;
      }
      if (found === 'none' && backgroundImage !== 'none') {
        found = backgroundImage;
      } else if (found === 'none' && !isClear(backgroundColor)) {
        found = hex(backgroundColor);
      }
    }
    return found;
  };
  const isShown = (element: Element) =>
    element.checkVisibility({ visibilityProperty: true }) && element.getClientRects().length > 0;

  const texts = new Map<string, Text>();
  const add = (element: Element, text: string, colour: string) => {
    const one = {
      ink: hex(colour),
      background: backgroundOf(element),
      isPreview: element.closest('[data-preview]') !== null,
    };
    texts.set(JSON.stringify(one), { text: text.trim().slice(0, 40), ...one });
  };
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  while (walker.nextNode()) {
    const { textContent, parentElement } = walker.currentNode;
    if (textContent?.trim() && parentElement && isShown(parentElement)) {
      add(parentElement, textContent, getComputedStyle(parentElement).color);
    }
  }
  for (const element of document.body.querySelectorAll('*')) {
    for (const place of ['::before', '::after']) {
      const { content, color } = getComputedStyle(element, place);
      if (!/^(none|normal|"\s*")$/.test(content) && isShown(element)) {
        add(element, `${place} ${content}`, color);
      }
    }
  }
  for (const field of document.querySelectorAll('input, select, textarea')) {
    if (isShown(field) && !field.matches('[type=checkbox], [type=radio], [type=color]')) {
      add(field, field.id, getComputedStyle(field).color);
    }
  }

  // The colours of a status, light or dark: a place that has one needs words too.
  const status = ['--need', '--needbg', '--ok', '--okbg'].map((name) => {
    const probe = document.createElement('p');
    probe.className = 'hidden';
    root.append(probe);
    probe.style.color = `var(${name})`;
    const { color } = getComputedStyle(probe);
    probe.remove();
    return color;
  });
  const wordless = [...document.body.querySelectorAll('*')]
    .filter((element) => {
      const { color, backgroundColor } = getComputedStyle(element);
      return isShown(element) && (status.includes(backgroundColor) || status.includes(color));
    })
    .filter((element) => !/\p{L}{2}/u.test(element.textContent))
    .map((element) => element.outerHTML);
  const palette = root.dataset.palette ?? 'lavender';
  return { isDark, palette, texts: [...texts.values()], wordless };
}
