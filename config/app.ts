import tailwindcss from '@tailwindcss/vite';
import react from '@vitejs/plugin-react';
import { defineConfig, type UserConfig } from 'vite';
import { PAGE_HEADERS } from './page-headers.ts';
import { readOrigin } from './origin.ts';

/**
 * The build settings that both apps share.
 *
 * @param originSetting the environment variable that holds the app's own web address
 */
export function appConfig(originSetting: string) {
  return defineConfig(({ command, mode, isPreview }): UserConfig => {
    const production = command === 'build' && mode === 'production';
    const origin = readOrigin(originSetting, process.env, production);
    // Only this computer can connect. The proxy keeps the browser's Host, which the server checks.
    const local = {
      host: '127.0.0.1',
      port: Number(new URL(origin).port),
      strictPort: true,
      proxy: {
        '/api': {
          target: `http://127.0.0.1:${process.env.FILESACROSS_HTTP_PORT ?? '18080'}`,
          changeOrigin: false,
        },
      },
    };
    return {
      plugins: [react(), tailwindcss()],
      define: { 'import.meta.env.VITE_ORIGIN': JSON.stringify(origin) },
      // Older browsers than these don't know light-dark() and other parts that we use.
      build: {
        target: ['chrome123', 'edge123', 'firefox120', 'safari17.5'],
        modulePreload: { polyfill: false },
        assetsInlineLimit: 0,
      },
      ...(command === 'serve' && !isPreview ? { server: local } : {}),
      ...(isPreview ? { preview: { ...local, headers: PAGE_HEADERS } } : {}),
    };
  });
}
