import { appendFileSync } from 'node:fs';
import type { Plugin } from 'vite';

/** Only the words of our own addresses. IDs and everything else that can be private is left out. */
const withoutIds = (address: string): string =>
  (address.split('?')[0] ?? '')
    .split('/')
    .map((part) => (/^[a-z-]*$/.test(part) ? part : '{id}'))
    .join('/');

/** A page can have the address that a practice chose, so only what kind it is. */
const withoutNames = (address: string): string => {
  const path = address.split('?')[0] ?? '';
  const ending = /\.[a-z0-9]{1,5}$/.exec(path)?.[0];
  return path === '/' ? path : ending ? `{file}${ending}` : '{page}';
};

/**
 * For the browser tests: when each question to the server and each page or file was asked for here, and
 * when it was answered. So what a browser never asked for can be told apart from what nobody answered.
 * WebKit sometimes never finishes one, and nobody knows why yet.
 */
export function requestLog(file: string, port: number): Plugin {
  return {
    name: 'request-log',
    configurePreviewServer({ middlewares }) {
      let count = 0;
      middlewares.use((request, response, next) => {
        const { method = '', url = '', httpVersion } = request;
        const about = `${String(port)} ${String(++count)} ${method} ${url.startsWith('/api/') ? withoutIds(url) : withoutNames(url)} HTTP/${httpVersion}`;
        const arrived = performance.now();
        const write = (happened: string) => {
          appendFileSync(file, `${new Date().toISOString()} ${about} ${happened}\n`);
        };
        write('arrived');
        const after = () => `after ${(performance.now() - arrived).toFixed(0)} ms`;
        response.once('close', () => {
          write(
            response.writableFinished
              ? `answered ${String(response.statusCode)} ${after()}`
              : `closed without an answer ${after()}`,
          );
        });
        next();
      });
    },
  };
}
