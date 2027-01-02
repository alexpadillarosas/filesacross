/**
 * Measures by hand an upload of 500 MB in parts from a real browser, which is closed halfway. MinIO on
 * this computer takes the place of S3, so the time says nothing about a clinic's connection, and there
 * is no scanner. Run with: node infra/upload-test/measure-upload.mjs
 */
import { chromium } from '@playwright/test';
import { startStandIn } from '../tests/s3-stand-in.mjs';
import { servePage } from '../tests/upload-page.mjs';
import { sign } from './s3.mjs';
import { finish, LARGE, prepare, publish } from './test.mjs';

const standIn = await startStandIn(`filesacross-upload-measure-${process.pid}`, [
  'uploads',
  'pages',
]);
/** @type {Awaited<ReturnType<typeof servePage>> | undefined} */
let server;
try {
  const pages = standIn.store('pages');
  server = await servePage(pages, standIn.origin);
  const place = {
    uploads: standIn.store('uploads'),
    pages,
    page: server.page,
    until: new Date(Date.now() + 3_600_000),
  };
  await publish(place);
  const { link } = await prepare(place);

  /** @param {number} until how many bytes, or the whole file */
  const send = async (until) => {
    const browser = await chromium.launch();
    try {
      const page = await browser.newPage();
      await page.goto(link);
      const large = page.locator('section').filter({ hasText: '500 MB' });
      await large.getByRole('button', { name: 'Start' }).click();
      if (until < LARGE) {
        await page.waitForFunction(
          (bytes) => (document.querySelectorAll('progress')[1]?.value ?? 0) >= bytes,
          until,
          { timeout: 600_000 },
        );
      } else {
        await large.getByText('Everything arrived.').waitFor({ timeout: 600_000 });
      }
      console.log(await page.locator('#result').textContent());
    } finally {
      await browser.close();
    }
  };
  console.log('Until the browser is closed:');
  await send(LARGE / 2);
  console.log('In a new browser:');
  await send(LARGE);
  await finish(place, link, {
    scan: () => Promise.resolve('nothing, because there is none here,'),
  });
  const name = `${link.slice(-32)}/large`;
  const { headers } = await fetch(sign(place.uploads, 'HEAD', name), { method: 'HEAD' });
  console.log(`The file has ${headers.get('content-length')} bytes. Expected: ${LARGE}.`);
} finally {
  server?.stop();
  standIn.stop();
}
