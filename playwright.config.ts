import { defineConfig, devices } from '@playwright/test';

const OTHERS = { firefox: devices['Desktop Firefox'], webkit: devices['Desktop Safari'] };

/** Run with scripts/e2e.sh or scripts/check-start.sh, which start the system first. */
export default defineConfig({
  testDir: 'e2e',
  outputDir: 'test-results',
  fullyParallel: true,
  forbidOnly: true,
  retries: 0,
  // More browsers at once brought down the graphics of macOS.
  workers: 4,
  // Long, because a busy computer is slow. What must be quick has its own limit in the test, and the
  // longest tests have more. scripts/e2e.sh limits each whole run.
  timeout: 90_000,
  expect: { timeout: 15_000 },
  reporter: [['list']],
  use: {
    ...devices['Desktop Chrome'],
    locale: 'en-AU',
    timezoneId: 'Australia/Sydney',
    // scripts/e2e.sh makes one for each run.
    ignoreHTTPSErrors: true,
    trace: 'retain-on-failure',
  },
  projects: [
    { name: 'start', testMatch: 'start.spec.ts', outputDir: 'test-results/start' },
    {
      name: 'running',
      testMatch: [
        'running.spec.ts',
        'sign-in.spec.ts',
        'mode.spec.ts',
        'links.spec.ts',
        'directory.spec.ts',
        'addresses.spec.ts',
        'address-change.spec.ts',
        'palette.spec.ts',
        'paletteCopy.spec.ts',
        'requests.spec.ts',
        'map.spec.ts',
        'mapKeyboard.spec.ts',
        'form.spec.ts',
        'upload-link.spec.ts',
        'upload.spec.ts',
        'notes.spec.ts',
        'search.spec.ts',
        'needs-you.spec.ts',
        'public-page.spec.ts',
        'public-form.spec.ts',
        'public-sign.spec.ts',
        'paper.spec.ts',
      ],
      outputDir: 'test-results/running',
    },
    // The other browsers, in the versions that belong to the locked Playwright.
    ...(['firefox', 'webkit'] as const).flatMap((name) => [
      {
        name,
        testMatch: [
          'screens.spec.ts',
          'links.spec.ts',
          'directory.spec.ts',
          'addresses.spec.ts',
          'address-change.spec.ts',
          'requests.spec.ts',
          'map.spec.ts',
          'mapKeyboard.spec.ts',
          'form.spec.ts',
          'upload-link.spec.ts',
          'upload.spec.ts',
          'paletteCopy.spec.ts',
          'notes.spec.ts',
          'search.spec.ts',
          'needs-you.spec.ts',
          'public-page.spec.ts',
          'public-form.spec.ts',
          'public-sign.spec.ts',
          'paper.spec.ts',
        ],
        outputDir: `test-results/${name}`,
        use: OTHERS[name],
        // More of WebKit at once make each other so slow that the app gives up its questions.
        ...(name === 'webkit' && { workers: 3 }),
      },
      {
        name: `${name} afterwards`,
        testMatch: 'super-admin.spec.ts',
        outputDir: `test-results/${name}-afterwards`,
        use: OTHERS[name],
        ...(name === 'webkit' && { workers: 3 }),
      },
    ]),
    // Ends every other way in of the only Super Admin, so it runs alone and late.
    { name: 'passkeys', testMatch: 'passkeys.spec.ts', outputDir: 'test-results/passkeys' },
    { name: 'outage', testMatch: 'outage.spec.ts', outputDir: 'test-results/outage', workers: 1 },
    // scripts/website.sh. It needs no server.
    ...(['chromium', 'firefox', 'webkit'] as const).map((name) => ({
      name: `website ${name}`,
      testMatch: 'website.spec.ts',
      outputDir: `test-results/website-${name}`,
      use: name === 'chromium' ? {} : OTHERS[name],
    })),
  ],
});
