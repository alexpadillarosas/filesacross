import { readFileSync } from 'node:fs';
import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig, type Plugin, type UserConfig } from 'vite';
import { staffHeaders, visitorHeaders } from './page-headers.ts';
import { portOf, readOrigin } from './origin.ts';
import { requestLog } from './request-log.ts';

/**
 * The build settings that both apps share.
 *
 * @param originSetting the environment variable that holds the app's own web address
 * @param plugins that only this app has
 */
export function appConfig(originSetting: string, ...plugins: Plugin[]) {
  return defineConfig(({ command, mode, isPreview }): UserConfig => {
    const production = command === 'build' && mode === 'production';
    // As the production web proxy sends them with a page, which no browser may keep (Q-51).
    const headers = {
      ...(originSetting === 'FILESACROSS_STAFF_ORIGIN'
        ? staffHeaders(process.env.RECORDS_ADDRESS, process.env.INCOMING_ADDRESS)
        : visitorHeaders(process.env.INCOMING_ADDRESS)),
      'Cache-Control': 'no-store',
    };
    const origin = readOrigin(originSetting, process.env, production);
    // Only this computer can connect. The proxy keeps the browser's Host, which the server checks.
    const local = {
      host: '127.0.0.1',
      port: portOf(origin),
      strictPort: true,
      proxy: {
        '/api': {
          target: `http://127.0.0.1:${process.env.FILESACROSS_HTTP_PORT ?? '18080'}`,
          changeOrigin: false,
        },
      },
    };
    const log = process.env.FILESACROSS_REQUEST_LOG;
    const forTests = isPreview && log ? [requestLog(log, portOf(origin))] : [];
    return {
      plugins: [react(), tailwindcss(), ...plugins, ...forTests],
      define: { 'import.meta.env.VITE_ORIGIN': JSON.stringify(origin) },
      // Older browsers than these don't know light-dark() and other parts that we use.
      build: {
        target: ['chrome123', 'edge123', 'firefox120', 'safari17.5'],
        modulePreload: { polyfill: false },
        assetsInlineLimit: 0,
      },
      ...(command === 'serve' && !isPreview ? { server: local } : {}),
      ...(isPreview ? { preview: { ...local, ...certificate(), headers } } : {}),
    };
  });
}

/** For the browser tests: Safari keeps our cookies only from an https address, even on localhost. */
function certificate() {
  const file = process.env.FILESACROSS_TEST_CERTIFICATE;
  return file ? { https: { cert: readFileSync(file), key: readFileSync(`${file}.key`) } } : {};
}
