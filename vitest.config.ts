import { defineConfig } from 'vitest/config';

/** Vitest reads style sheets as empty, but the shades of a practice are calculated from this one. */
const css = { include: [/ui-tokens\/src\/tokens\.css/] };

const app = (name: string) => ({
  define: { 'import.meta.env.VITE_ORIGIN': JSON.stringify('http://app.localhost') },
  test: {
    name,
    environment: 'jsdom',
    css,
    include: [`${name}/src/**/*.test.{ts,tsx}`],
    // On a busy computer. A test that runs out of time leaves its page open and spoils those after it.
    testTimeout: 20_000,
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
          css,
          include: ['{config,infra,scripts,ui-tokens}/**/*.test.{ts,mjs}'],
          // The code checkers start slowly on a busy computer.
          testTimeout: 120_000,
        },
      },
    ],
  },
});
