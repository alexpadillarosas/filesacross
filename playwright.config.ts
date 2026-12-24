import { defineConfig, devices } from '@playwright/test';

/** Run with scripts/e2e.sh or scripts/check-start.sh, which start the system first. */
export default defineConfig({
  testDir: 'e2e',
  outputDir: 'test-results',
  fullyParallel: true,
  forbidOnly: true,
  retries: 0,
  reporter: [['list']],
  use: {
    ...devices['Desktop Chrome'],
    locale: 'en-AU',
    timezoneId: 'Australia/Sydney',
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'start', testMatch: 'start.spec.ts', outputDir: 'test-results/start' },
    {
      name: 'running',
      testMatch: ['running.spec.ts', 'sign-in.spec.ts'],
      outputDir: 'test-results/running',
    },
    { name: 'outage', testMatch: 'outage.spec.ts', outputDir: 'test-results/outage', workers: 1 },
  ],
});
