/**
 * Tries the page and the commands of the upload test in three browsers, with small files and MinIO in
 * place of S3. Run with: node --test infra/tests/upload-test.check.mjs
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { setTimeout as pause } from 'node:timers/promises';
import AxeBuilder from '@axe-core/playwright';
import { chromium, firefox, webkit } from '@playwright/test';
import { arrived, ask, Refusal, sign, start } from '../upload-test/s3.mjs';
import { explain, finish, KINDS, prepare, publish, scanned, scans } from '../upload-test/test.mjs';
import { startStandIn } from './s3-stand-in.mjs';
import { headers, servePage } from './upload-page.mjs';

/** The smallest that S3 takes. */
const PART = 5 * 1024 * 1024;
const LARGE = 2 * PART + 1_000;

/** @type {Awaited<ReturnType<typeof startStandIn>> | undefined} */
let standIn;
let origin = '';
/** @type {Awaited<ReturnType<typeof servePage>> | undefined} */
let server;
/** @type {Parameters<typeof prepare>[0]} */
let place;

before(async () => {
  standIn = await startStandIn(`filesacross-upload-check-${process.pid}`, ['uploads', 'pages']);
  origin = standIn.origin;
  const pages = standIn.store('pages');
  server = await servePage(pages, standIn.origin);
  place = {
    uploads: standIn.store('uploads'),
    pages,
    page: server.page,
    until: new Date(Date.now() + 3_600_000),
  };
  await publish(place);
});

after(() => {
  // Also when the start failed halfway.
  server?.stop();
  standIn?.stop();
});

/** No scanner here. @returns {Promise<string>} */
const unscanned = () => Promise.resolve('not scanned here');

/** @param {string} link */
async function finished(link) {
  /** @type {string[]} */
  const lines = [];
  await finish(place, link, { scan: unscanned, say: (line) => lines.push(line) });
  return lines.join('\n');
}

const link = async () =>
  (await prepare(place, { small: 1_000_000, large: LARGE, part: PART })).link;

/** @typedef {{ until: string, uploads: Awaited<ReturnType<typeof import('../upload-test/s3.mjs').ticket>>[] }} Ticket */

/** Changes the ticket of a link. @param {string} address @param {(ticket: Ticket) => void} change */
async function rewrite(address, change) {
  const name = `tickets/${address.slice(-32)}.json`;
  const whole = await ask(place.pages, 'GET', name);
  /** @type {Ticket} */
  const ticket = JSON.parse(whole);
  change(ticket);
  await ask(place.pages, 'PUT', name, { body: JSON.stringify(ticket) });
  return { ticket, restore: () => ask(place.pages, 'PUT', name, { body: whole }) };
}

/** Chromium with an own page. @param {(page: import('@playwright/test').Page) => Promise<void>} task */
async function inChromium(task) {
  const browser = await chromium.launch();
  try {
    await task(await browser.newPage());
  } finally {
    await browser.close();
  }
}

/**
 * Presses Start and waits until a part is sent. Only then may the time of the page pass: before, it asks
 * for the list of parts, which has a time limit of its own.
 * @param {import('@playwright/test').Page} page @param {string | RegExp} address of the part
 */
async function startSending(page, address) {
  const sent = page.waitForRequest(address);
  await press(page.locator('section').first(), 'Start');
  await sent;
}

/** Lets the time of the page pass until the text is there. @param {import('@playwright/test').Page} page @param {string} text @param {number} step */
async function passUntil(page, text, step) {
  for (let tries = 0; !(await page.getByText(text).first().isVisible()); tries++) {
    assert.ok(tries < 200, `"${text}" did not come`);
    await page.clock.runFor(step);
    await pause(50);
  }
}

/**
 * By keyboard, because the mouse of Playwright's WebKit misses buttons on some Macs.
 * @param {import('@playwright/test').Locator | import('@playwright/test').Page} place
 * @param {string} name
 */
const press = (place, name) => place.getByRole('button', { name }).first().press('Enter');

describe('the page', () => {
  for (const kind of [chromium, firefox, webkit]) {
    it(`continues an upload after it was cut off, in ${kind.name()}`, async () => {
      const browser = await kind.launch();
      try {
        const address = await link();
        const page = await (await browser.newContext({ locale: 'en-AU' })).newPage();
        /** @type {string[]} */
        const refusals = [];
        page.on('console', (message) => {
          if (message.text().includes('Content Security Policy')) refusals.push(message.text());
        });
        // The last part never gets through. Not with Playwright's own way to stop requests: WebKit then
        // loses what is sent with all the others.
        const { ticket: cut, restore } = await rewrite(address, ({ uploads }) => {
          const last = uploads[1]?.parts[2];
          assert.ok(last);
          last.address = `${place.page}/hangs`;
        });

        const began = Date.now();
        const say = (/** @type {string} */ what) => console.log('DIAG', Date.now() - began, what.replace(/\?.*/, ''));
        page.on('console', (m) => say('console ' + m.text()));
        page.on('pageerror', (e) => say('pageerror ' + e.message));
        page.on('request', (r) => say('request ' + r.method() + ' ' + r.url()));
        page.on('response', (r) => say('response ' + r.status() + ' ' + r.url()));
        page.on('requestfailed', (r) => say('requestfailed ' + r.failure()?.errorText + ' ' + r.url()));
        page.on('framenavigated', (f) => say('navigated ' + f.url()));
        const look = setInterval(() => void page.evaluate(() => document.body.innerText + ' | ' + document.readyState + ' | hash ' + location.hash.length).then((x) => say('text ' + x.replace(/\s+/g, ' ')), (e) => say('text failed ' + e)), 5000);
        look.unref();
        await page.goto(address);
        say('goto done');
        const small = page.locator('section').filter({ hasText: '1 MB' }).first();
        const large = page.locator('section').filter({ hasText: '10 MB' });
        await press(small, 'Start the 1 MB file');
        await small.getByText('Everything arrived.').waitFor();

        await press(large, 'Start');
        const { name = '', uploadId = '' } = cut.uploads[1] ?? {};
        for (let tries = 0; (await arrived(place.uploads, name, uploadId)).length < 2; tries++) {
          assert.ok(tries < 300, 'the first two parts did not arrive');
          await pause(100);
        }
        await press(large, 'Stop');
        await large.getByText('Stopped. Press').waitFor();
        await restore();
        assert.match(await finished(address), /10 MB: only 2 of 3 parts arrived/);

        // As after the browser was closed. What it noted before is still there.
        await page.reload();
        await page.getByText('Test file of 10 MB: stopped at').waitFor();
        await press(large, 'Start the 10 MB file');
        await large.getByText('Everything arrived.').waitFor();
        const result = await page.locator('#result').textContent();
        assert.match(result ?? '', /10 MB: continues after 2 of 3 parts/);

        const { violations } = await new AxeBuilder({ page }).analyze();
        assert.deepEqual(violations, []);
        assert.deepEqual(refusals, []);
        assert.match(
          await finished(address),
          /1 MB: was finished before\. Scanner: not scanned here[^]*10 MB: put together/,
        );
      } finally {
        await browser.close();
      }
    });
  }

  it('says that the storage is blocked, and what the storage answered', async () => {
    await inChromium(async (page) => {
      await page.goto(await link());
      await page.route(`${origin}/**`, (route) => route.abort());
      await press(page, 'Start');
      await page.getByText('the storage: can’t be reached from this computer').waitFor();
      await page.unrouteAll();
      let asked = 0;
      await page.route(/partNumber=/, (route) => {
        asked++;
        return route.fulfill({
          status: 403,
          headers: { 'access-control-allow-origin': '*' },
          body: 'Blocked by the invented filter',
        });
      });
      await press(page, 'Continue');
      await page.getByText('403, an answer that is not from S3').waitFor();
      await page.getByText('Stopped. Press').waitFor();
      assert.equal(asked, 1);
    });
  });

  it('can’t see the status of a filter that allows no other page to read it', async () => {
    await inChromium(async (page) => {
      await page.clock.install();
      const address = await link();
      await rewrite(address, ({ uploads }) => {
        const [part] = uploads[0]?.parts ?? [];
        assert.ok(part && server);
        part.address = server.refusing;
      });
      await page.goto(address);
      await startSending(page, '**/refused');
      await passUntil(page, 'try 3: no answer: the connection was cut or blocked', 100);
      assert.doesNotMatch((await page.locator('#result').textContent()) ?? '', /403/);
      assert.ok(server && server.refused() >= 3);
    });
  });

  it('never takes the answer of a filter for a file that arrived', async () => {
    await inChromium(async (page) => {
      const fake = {
        status: 200,
        headers: { 'access-control-allow-origin': '*' },
        body: '<html><p>Welcome</p></html>',
      };
      await page.goto(await link());
      await page.route(/partNumber=/, (route) => route.fulfill(fake));
      await press(page, 'Start');
      await page.getByText('S3 has only 0 of 1 parts, although').waitFor();
      await page.unrouteAll();
      await page.route(`${origin}/**`, (route) => route.fulfill(fake));
      await press(page, 'Continue');
      await page.getByText('the storage: 200, an answer that is not from S3').waitFor();
      assert.equal(await page.getByText('Everything arrived.').count(), 0);
    });
  });

  it('tries a part again after a fault that can pass, and no more than three times', async () => {
    await inChromium(async (page) => {
      await page.clock.install();
      await page.goto(await link());
      const headers = { 'access-control-allow-origin': '*' };
      const slow = '<Error><Code>RequestTimeout</Code></Error>';
      /** @type {((route: import('@playwright/test').Route) => Promise<void>)[]} */
      const faults = [
        (route) => route.fulfill({ status: 503, headers }),
        (route) => route.fulfill({ status: 400, headers, body: slow }),
        (route) => route.continue(),
        (route) => route.abort(),
        (route) => route.fulfill({ status: 429, headers }),
        (route) => route.fulfill({ status: 408, headers }),
      ];
      let asked = 0;
      await page.route(/partNumber=/, (route) => (faults[asked++] ?? faults[3])?.(route));
      await startSending(page, /partNumber=/);
      await passUntil(page, 'Everything arrived.', 100);
      assert.equal(asked, 3);

      // The one part of another visit: each of its three tries fails.
      await page.goto(await link());
      await startSending(page, /partNumber=/);
      await passUntil(page, 'part 1, try 3: 408, an answer that is not from S3', 100);
      await page.getByText('Stopped. Press').waitFor();
      assert.equal(asked, 6);
    });
  });

  it('stops at once, also while it asks which parts are there', async () => {
    await inChromium(async (page) => {
      const address = await link();
      await rewrite(address, ({ uploads }) => {
        for (const upload of uploads) upload.list = `${place.page}/hangs`;
      });
      let asked = 0;
      page.on('request', (request) => {
        if (request.url().includes('partNumber=')) asked++;
      });
      await page.goto(address);
      await press(page, 'Start');
      await press(page, 'Stop');
      await page.getByText('Stopped. Press').waitFor();
      await page.getByRole('button', { name: 'Continue the 1 MB file' }).waitFor();
      assert.equal(asked, 0);
    });
  });

  it('gives up when nothing moves, and calls that something else than blocked', async () => {
    await inChromium(async (page) => {
      await page.clock.install();
      const address = await link();
      const { restore } = await rewrite(address, ({ uploads }) => {
        for (const upload of uploads) upload.list = `${place.page}/hangs`;
      });
      await page.goto(address);
      await press(page, 'Start');
      await passUntil(page, 'the storage: no answer in 30 seconds', 10_000);
      await restore();
      await rewrite(address, ({ uploads }) => {
        for (const { parts } of uploads) {
          for (const part of parts) part.address = `${place.page}/hangs`;
        }
      });
      await page.reload();
      await startSending(page, '**/hangs');
      await passUntil(page, 'try 3: nothing moved for 5 minutes', 30_000);
    });
  });

  it('tells a ticket that is gone from one that a filter holds back', async () => {
    await inChromium(async (page) => {
      const address = await link();
      const old = await link();
      await rewrite(old, (ticket) => {
        ticket.until = new Date(Date.now() - 1_000).toISOString();
      });
      await page.goto(address);
      await page.locator('section').nth(1).waitFor();
      // The same tab, where only the part after "#" changes.
      await page.goto(old);
      await page.getByText('This link has run out.').waitFor();
      assert.equal(await page.locator('section').count(), 0);

      await page.route('**/tickets/*', (route) => route.fulfill({ status: 403, body: 'Blocked' }));
      await page.goto(address);
      await page.getByText('was refused with 403, perhaps by a filter').waitFor();
      await page.unrouteAll();
      await page.route('**/tickets/*', (route) => route.fulfill({ body: '<p>Welcome</p>' }));
      await page.reload();
      await page.getByText('Something else came in place of the ticket').waitFor();
      await page.unrouteAll();
      await page.route('**/tickets/*', (route) => route.abort());
      await page.reload();
      await page.getByText('The ticket of this link: can’t be reached').waitFor();
    });
  });

  it('forgets what it noted when the link has run out', async () => {
    await inChromium(async (page) => {
      await page.clock.install();
      const address = await link();
      await page.goto(address);
      await page.locator('section').nth(1).waitFor();
      const kept = () => page.evaluate(() => Object.keys(localStorage));
      assert.deepEqual(await kept(), [`upload-test:${address.slice(-32)}`]);
      await page.clock.fastForward(2 * 3_600_000);
      await page.reload();
      await page.getByText('This link has run out.').waitFor();
      assert.deepEqual(await kept(), []);
      assert.equal(await page.locator('#result').textContent(), '');
    });
  });

  it('comes with every header of the template', async () => {
    const answer = await fetch(place.page);
    const { 'content-security-policy': policy = '', ...others } = headers();
    for (const [name, value] of Object.entries(others)) {
      assert.equal(answer.headers.get(name), value);
    }
    assert.equal(
      answer.headers.get('content-security-policy')?.split(';').length,
      policy.split(';').length,
    );
  });

  it('does nothing without a whole link, and has no field for a file', async () => {
    const browser = await chromium.launch();
    try {
      const page = await browser.newPage();
      await page.goto(place.page);
      await page.getByText('This link is not complete.').waitFor();
      await page.goto(`${place.page}/?again#${'0'.repeat(32)}`);
      await page.getByText('This link has run out.').waitFor();
      assert.equal(await page.locator('input, button').count(), 0);
    } finally {
      await browser.close();
    }
  });
});

describe('a signed address', () => {
  it('takes only its own part, at its own length, and nothing after its time', async () => {
    const { uploads } = place;
    const upload = await start(uploads, 'one');
    const query = { partNumber: '1', uploadId: upload };
    const address = sign(uploads, 'PUT', 'one', { query, length: 10 });
    /** @param {string} to @param {number} length */
    const put = async (to, length) =>
      (await fetch(to, { method: 'PUT', body: 'x'.repeat(length) })).status;
    assert.equal(await put(address, 11), 403);
    assert.equal(await put(address.replace('partNumber=1', 'partNumber=2'), 10), 403);
    const old = new Date(Date.now() - 120_000);
    assert.equal(await put(sign(uploads, 'PUT', 'one', { query, seconds: 60, now: old }), 10), 403);
    assert.deepEqual(await arrived(uploads, 'one', upload), []);
    assert.equal(await put(address, 10), 200);
    assert.equal((await arrived(uploads, 'one', upload)).length, 1);
  });

  it('is never repeated in a message about a refusal', async () => {
    await assert.rejects(ask(place.uploads, 'GET', 'missing'), (/** @type {Error} */ problem) => {
      assert.match(problem.message, /404 NoSuchKey/);
      assert.doesNotMatch(problem.message, /Signature|http/);
      return true;
    });
  });
});

describe('the files for the scanner', () => {
  it('are each sent in parts and named with their result', async () => {
    /** @type {string[]} */
    const lines = [];
    /** @type {string[]} */
    const names = [];
    await scans(place, (kind) => new TextEncoder().encode(kind), {
      scan: (_, name) => {
        names.push(name);
        return Promise.resolve('NO_THREATS_FOUND');
      },
      say: (line) => lines.push(line),
    });
    assert.equal(lines.length, KINDS.length);
    assert.match(lines[0] ?? '', /^letter\.pdf: put together in .*Scanner: NO_THREATS_FOUND, /);
    assert.equal(await ask(place.uploads, 'GET', names[0] ?? ''), 'letter.pdf');
  });
});

describe('the answer of the scanner', () => {
  it('is what stands on the file, as soon as it is there', async () => {
    const { uploads } = place;
    await ask(uploads, 'PUT', 'marked', { body: 'invented' });
    assert.match(await scanned(uploads, 'marked', { patience: 0 }), /nothing yet/);
    const waiting = scanned(uploads, 'marked', { every: 50, patience: 60_000 });
    standIn?.mark('uploads', 'marked', 'GuardDutyMalwareScanStatus=THREATS_FOUND&other=1');
    assert.equal(await waiting, 'THREATS_FOUND');
  });

  it('is waited for after one failed question, but not after a refusal', async (test) => {
    const { uploads } = place;
    const real = globalThis.fetch;
    let asked = 0;
    test.mock.method(globalThis, 'fetch', (/** @type {string} */ address) =>
      ++asked === 1
        ? Promise.reject(new TypeError('cut'))
        : asked === 2
          ? Promise.resolve(new Response('', { status: 503 }))
          : real(address),
    );
    assert.equal(await scanned(uploads, 'marked', { every: 1 }), 'THREATS_FOUND');
    assert.equal(asked, 3);
    await assert.rejects(scanned(uploads, 'never sent', { every: 1 }), /404/);
    assert.equal(asked, 4);
  });
});

describe('finishing', () => {
  it('shows every fault that is not a file finished before', async (test) => {
    const address = await link();
    const real = globalThis.fetch;
    const ended = '<Error><Code>ExpiredToken</Code></Error>';
    test.mock.method(
      globalThis,
      'fetch',
      (/** @type {string} */ to, /** @type {RequestInit} */ how) =>
        to.includes('uploadId=')
          ? Promise.resolve(new Response(ended, { status: 400 }))
          : real(to, how),
    );
    await assert.rejects(finished(address), (problem) => {
      assert.ok(problem instanceof Refusal);
      assert.match(explain(problem), /The sign-in has ended/);
      return true;
    });
  });
});

describe('a link', () => {
  it('ends before the sign-in does, and isn’t made after it', async () => {
    const until = new Date(Date.now() + 1_800_000);
    const made = await prepare({ ...place, until }, { small: 10, large: 10, part: PART });
    assert.ok(made.until < until && made.until.getTime() > until.getTime() - 120_000);
    const { ticket } = await rewrite(made.link, () => undefined);
    assert.equal(ticket.until, made.until.toISOString());
    const signed = new URL(ticket.uploads[0]?.list ?? '').searchParams.get('X-Amz-Expires');
    assert.ok(Number(signed) <= 1_740);
    await assert.rejects(prepare({ ...place, until: new Date() }), /The sign-in has ended/);
  });
});
