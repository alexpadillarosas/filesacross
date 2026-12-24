import { defineConfig } from 'vitest/config';

const app = (name: string) => ({
  define: { 'import.meta.env.VITE_ORIGIN': JSON.stringify('http://app.localhost') },
  test: {
    name,
    environment: 'jsdom',
    include: [`${name}/src/**/*.test.{ts,tsx}`],
  },
});

export default defineConfig({
  test: {
    env: { TZ: 'UTC' },
    projects: [
      app('staff-app'),
      app('secure-app'),
      {
        test: {
          name: 'tools',
          environment: 'node',
          include: ['{config,infra,scripts,ui-tokens}/**/*.test.{ts,mjs}'],
          // The code checkers start slowly on a busy computer.
          testTimeout: 120_000,
        },
      },
    ],
  },
});
