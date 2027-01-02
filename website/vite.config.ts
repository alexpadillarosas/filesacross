import { join } from 'node:path';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig } from 'vite';
import { WEBSITE_HEADERS } from '../config/page-headers.ts';
import { readFirstPages, readPages, WEBSITE, websitePages } from '../config/website.ts';

/**
 * Two websites: the five pages, and the simple first page (--mode first). Each has a build for
 * publishing, which stops while something in it isn't true or is missing: --mode publish and
 * --mode publish-first. The other builds show drafts, and must never be put online.
 */
export default defineConfig(({ mode }) => {
  const isFirst = mode === 'first' || mode === 'publish-first';
  const isPublished = mode === 'publish' || mode === 'publish-first';
  return {
    // No page takes the place of a missing one.
    appType: 'mpa',
    // Everything online comes from a page, so that the checks see it.
    publicDir: false,
    // The tests show this draft in a folder of the other website.
    ...(mode === 'first' ? { base: './' } : {}),
    plugins: [websitePages({ isFirst, isPublished }, process.env), tailwindcss()],
    build: {
      // Older browsers than these don't know light-dark().
      target: ['chrome123', 'edge123', 'firefox120', 'safari17.5'],
      modulePreload: { polyfill: false },
      assetsInlineLimit: 0,
      emptyOutDir: true,
      ...(isPublished || isFirst
        ? { outDir: join(import.meta.dirname, '../target/website', mode) }
        : {}),
      rolldownOptions: {
        input: (isFirst ? readFirstPages() : readPages()).map((page) => join(WEBSITE, page)),
      },
    },
    preview: { host: '127.0.0.1', port: 15213, strictPort: true, headers: WEBSITE_HEADERS },
  };
});
