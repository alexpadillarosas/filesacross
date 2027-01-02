import { errors, test as base } from '@playwright/test';

/** Long for a page of ours, and short for a test: our server answers within milliseconds. */
const STALLED = 20_000;
/** In a measurement, up to 6 of 100 such loads stalled on a busy computer, and 1 of 10 second tries. */
const TRIES = 3;

/**
 * The test of Playwright, with an answer to one fault of WebKit on Linux. Our pages have a
 * Cross-Origin-Opener-Policy, so a load from an empty tab or from another site begins in a new
 * process. Sometimes WebKit then never goes on, although it has the answer, and the old page stays:
 * https://bugs.webkit.org/show_bug.cgi?id=327297.
 *
 * Only such a load is begun again, at most twice, and the log says so. It counts as such a load only
 * as long as the old page is still there, so nothing of the new one ran yet. Every other load that
 * takes long still fails, and so does the last try.
 */
export const test = base.extend<object, { stalledLoads: undefined }>({
  stalledLoads: [
    async ({ browser }, use) => {
      if (browser.browserType().name() !== 'webkit') {
        await use(undefined);
        return;
      }
      const page = await browser.newPage();
      const pages = Object.getPrototypeOf(page) as typeof page;
      await page.close();
      // eslint-disable-next-line @typescript-eslint/unbound-method -- it is called with its page below
      const goto = pages.goto;
      pages.goto = async function (address, options = {}) {
        let before = this.url();
        // A test with a limit of its own means exactly that one.
        if (options.timeout !== undefined || address === 'about:blank') {
          return goto.call(this, address, options);
        }
        for (let tried = 1; tried < TRIES; tried++) {
          try {
            return await goto.call(this, address, { ...options, timeout: STALLED });
          } catch (error) {
            if (!(error instanceof errors.TimeoutError) || this.url() !== before) {
              throw error;
            }
          }
          console.warn('WebKit never went on with a page load, so it is begun again.');
          await goto.call(this, 'about:blank');
          before = this.url();
        }
        return goto.call(this, address, options);
      };
      await use(undefined);
      pages.goto = goto;
    },
    { scope: 'worker', auto: true },
  ],
});
