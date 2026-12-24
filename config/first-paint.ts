import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Plugin } from 'vite';

/**
 * Puts a small script in the head, which the browser runs before it paints anything. Vite itself
 * would leave such a script out of the build, or load it too late as a module.
 *
 * @param file in the folder of the app
 */
export function firstPaint(file: string): Plugin {
  let root = '';
  let building = false;
  return {
    name: 'filesacross-first-paint',
    configResolved(config) {
      root = config.root;
      building = config.command === 'build';
    },
    buildStart() {
      if (building) {
        this.emitFile({
          type: 'asset',
          name: 'firstPaint.js',
          // Without the comments, because every visit waits for it.
          source: readFileSync(join(root, file), 'utf8').replace(/^\s*\/\/.*\n/gm, ''),
        });
      }
    },
    transformIndexHtml(_, { bundle }) {
      const name = Object.values(bundle ?? {}).find(
        (one) => one.type === 'asset' && one.names.includes('firstPaint.js'),
      )?.fileName;
      if (building && !name) {
        throw new Error(`${file} is missing in the build`);
      }
      return [{ tag: 'script', attrs: { src: `/${name ?? file}` }, injectTo: 'head-prepend' }];
    },
  };
}
