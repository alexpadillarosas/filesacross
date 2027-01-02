/**
 * Tries infra/caddy/Caddyfile in the real Caddy. A second Caddy beside it takes the place of the
 * server, and answers with what the proxy sent it. Run with: node --test infra/tests/proxy.check.mjs
 */
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { once } from 'node:events';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { connect } from 'node:net';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { setTimeout as pause } from 'node:timers/promises';
import { parse } from 'yaml';
import { staffHeaders, visitorHeaders } from '../../config/page-headers.ts';

// Caddy makes its own certificates for these names, and asks nobody for one.
const STAFF = 'app.localhost';
const VISITOR = 'secure.localhost';
const STORE = 'https://invented-incoming.s3.ap-southeast-2.amazonaws.com';
const RECORDS = 'https://invented-records.s3.ap-southeast-2.amazonaws.com';
const TOKEN = 'invented-token-5f2c';
/** As long as the code that a phone scans. */
const CODE = 'Inv3nted-c0de_ZqWxYvUtSrPnMkLjHgFdBcA98765x';
const REFERENCE = '7KQ-4TX';
/** Of an open form. It names nobody, but the log needs no ID either. */
const FORM_ID = '0190c1a0-0000-7000-8000-00000000000f';
const PROXY = `filesacross-proxy-check-${process.pid}`;
const SERVER = `${PROXY}-server`;
/** Answers only after so many seconds, which is longer than the proxy waits for all but a scan. */
const THINKER = `${PROXY}-thinker`;
const LATE = 45;

/** @type {{ services: { caddy: { image: string } } }} */
const compose = parse(readFileSync('infra/tests/compose.yaml', 'utf8'));
const IMAGE = compose.services.caddy.image;
const FORWARDED = [
  'X-Forwarded-For',
  'Forwarded',
  'X-Real-IP',
  'X-Client-IP',
  'True-Client-IP',
  'CF-Connecting-IP',
];

/** In bytes. More than everything between the server and a browser that reads nothing can hold. */
const LARGE = 64 * 1024 * 1024;

/** Long enough to be worth compressing. @param {string} app */
const page = (app) => `page of ${app} `.repeat(100);

/** @type {string} */
let folder;
/** @type {Record<'http' | 'https', number>} */
let ports;
/** The test Caddy's own root certificate, so that certificates are really checked. @type {string} */
let ca;

/** @param {string[]} command */
const docker = (...command) => execFileSync('docker', command, { encoding: 'utf8' });

/**
 * @param {string} host
 * @param {string} path
 * @param {{ headers?: Record<string, string>, plain?: boolean, name?: string, send?: string, patience?: number }} [options]
 * @returns {Promise<{ status: number, headers: import('node:http').IncomingHttpHeaders, body: string }>}
 */
function get(host, path, { headers = {}, plain = false, name = host, send, patience = 5000 } = {}) {
  const options = {
    host: '127.0.0.1',
    port: plain ? ports.http : ports.https,
    path,
    method: send === undefined ? 'GET' : 'POST',
    headers: { host, ...headers },
    agent: false,
    timeout: patience,
  };
  return new Promise((done, failed) => {
    const question = plain
      ? httpRequest(options)
      : httpsRequest({ ...options, servername: name, ca });
    question.on('error', failed);
    question.on('timeout', () => question.destroy(new Error('no answer')));
    question.on('response', (answer) => {
      let body = '';
      answer.setEncoding('utf8');
      answer.on('data', (/** @type {string} */ part) => (body += part));
      answer.on('end', () => {
        done({ status: answer.statusCode ?? 0, headers: answer.headers, body });
      });
    });
    question.end(send);
  });
}

/**
 * The answer to a request whose headers don't have to fit its body.
 * @param {Record<string, string>} headers
 * @param {string} body
 * @returns {Promise<number | undefined>}
 */
function statusOf(headers, body) {
  const question = httpsRequest({
    ...{ host: '127.0.0.1', port: ports.https, servername: STAFF, ca, agent: false },
    ...{ method: 'POST', path: '/api/staff/read', headers: { host: STAFF, ...headers } },
    timeout: 5000,
  });
  return new Promise((done, failed) => {
    question.on('error', failed);
    question.on('timeout', () => question.destroy(new Error('no answer')));
    question.on('response', (answer) => {
      done(answer.statusCode);
      question.destroy();
    });
    question.flushHeaders();
    question.end(body);
  });
}

/**
 * How many bytes arrive of a large file when a browser reads only a little of it for a while: 1 MB every 5 seconds.
 * @param {string} host
 * @param {string} path
 * @param {number} rest in milliseconds
 * @returns {Promise<number>}
 */
function readSlowly(host, path, rest) {
  return new Promise((done, failed) => {
    const question = httpsRequest({
      ...{ host: '127.0.0.1', port: ports.https, servername: host, ca, agent: false },
      ...{ path, headers: { host } },
    });
    let read = 0;
    question.on('error', failed);
    question.on('response', (answer) => {
      let wanted = 0;
      const more = setInterval(() => {
        wanted += 1024 * 1024;
        answer.resume();
      }, 5_000);
      void pause(rest).then(() => {
        clearInterval(more);
        wanted = Infinity;
        answer.resume();
      });
      answer.on('data', (/** @type {Buffer} */ part) => {
        read += part.length;
        if (read >= wanted) answer.pause();
      });
      answer.pause();
      answer.on('error', () => undefined);
      answer.on('close', () => {
        done(read);
      });
    });
    question.end();
  });
}

/** Caddy leaves a space where there is no store, which means nothing. @param {unknown} header */
const tidy = (header) =>
  typeof header === 'string' ? header.replaceAll(/ +(?=[ ;])/g, '') : header;

/**
 * @param {import('node:http').IncomingHttpHeaders} headers
 * @param {string | undefined} [host]
 */
function assertPageHeaders(headers, host = STAFF) {
  const expected = host === STAFF ? staffHeaders(RECORDS, STORE) : visitorHeaders(STORE);
  for (const [name, value] of Object.entries(expected)) {
    assert.equal(tidy(headers[name.toLowerCase()]), value, name);
  }
}

before(async () => {
  folder = mkdtempSync(join(tmpdir(), 'filesacross-proxy-'));
  chmodSync(folder, 0o755);
  for (const app of ['staff-app', 'secure-app']) {
    mkdirSync(join(folder, app, 'assets'), { recursive: true });
    writeFileSync(join(folder, app, 'index.html'), page(app));
    writeFileSync(join(folder, app, 'assets', 'a.js'), 'script');
  }
  const heard = FORWARDED.map((name) => `${name}={header.${name}}`).join('|');
  // "read" reads what was sent before it answers, as the real server does.
  writeFileSync(
    join(folder, 'Server'),
    `{\n\tadmin off\n}\nhttp://:18080 {\n\trespond /api/staff/long "${'long '.repeat(400)}"\n\trespond /api/staff/read "{http.request.body}"\n\theader FilesAcross-Version 1.0.0-invented\n\t@late path_regexp /late/\n\thandle @late {\n\t\treverse_proxy 127.0.0.1:18090\n\t}\n\t@slow path_regexp /slow/\n\thandle @slow {\n\t\troot /slow\n\t\trewrite * /scan\n\t\tfile_server\n\t}\n\trespond "host={host}|${heard}"\n}\n`,
  );
  writeFileSync(
    join(folder, 'late'),
    `#!/bin/sh\nsleep ${LATE}\nprintf 'HTTP/1.1 200 OK\\r\\nContent-Length: 4\\r\\nConnection: close\\r\\n\\r\\nlate'\n`,
    { mode: 0o755 },
  );
  mkdirSync(join(folder, 'slow'));
  writeFileSync(join(folder, 'slow', 'scan'), Buffer.alloc(LARGE));
  docker(
    ...['run', '--detach', '--name', PROXY, '--tmpfs', '/run/caddy'],
    ...['--publish', '127.0.0.1::80', '--publish', '127.0.0.1::443'],
    ...['--env', `STAFF_HOST=${STAFF}`, '--env', `VISITOR_HOST=${VISITOR}`],
    ...['--env', `INCOMING_ADDRESS=${STORE}`, '--env', `RECORDS_ADDRESS=${RECORDS}`],
    ...['--volume', `${folder}:/opt/filesacross/current:ro`],
    ...['--volume', `${resolve('infra/caddy/Caddyfile')}:/etc/caddy/Caddyfile:ro`, IMAGE],
  );
  docker(
    ...['run', '--detach', '--name', SERVER, '--network', `container:${PROXY}`],
    ...['--volume', `${join(folder, 'slow')}:/slow:ro`],
    ...['--volume', `${join(folder, 'Server')}:/etc/caddy/Caddyfile:ro`, IMAGE],
  );
  docker(
    ...['run', '--detach', '--name', THINKER, '--network', `container:${PROXY}`],
    ...['--volume', `${join(folder, 'late')}:/late:ro`],
    ...['--entrypoint', 'nc', IMAGE, '-lk', '-p', '18090', '-e', '/late'],
  );
  /** @param {string} port */
  const published = (port) => Number(docker('port', PROXY, port).trim().split(':').pop());
  ports = { http: published('80'), https: published('443') };

  for (let tries = 0; ; tries++) {
    const root = '/data/caddy/pki/authorities/local/root.crt';
    ca = spawnSync('docker', ['exec', PROXY, 'cat', root], { encoding: 'utf8' }).stdout;
    const answers = await Promise.all([get(STAFF, '/api/staff/x'), get(VISITOR, '/')]).catch(
      () => [],
    );
    if (answers.length > 0 && answers.every(({ status }) => status === 200)) {
      return;
    }
    assert.ok(tries < 100, `The proxy did not start: ${docker('logs', PROXY)}`);
    await pause(200);
  }
});

after(() => {
  spawnSync('docker', ['rm', '--force', '--volumes', THINKER, SERVER, PROXY]);
  rmSync(folder, { recursive: true, force: true });
});

describe('pages', () => {
  it('each address opens its own app, also at a deeper address', async () => {
    for (const [host, app] of [
      [STAFF, 'staff-app'],
      [VISITOR, 'secure-app'],
    ]) {
      for (const path of ['/', '/some/page?x=1']) {
        const { status, headers, body } = await get(host ?? '', path);
        assert.equal(status, 200);
        assert.equal(body, page(app ?? ''));
        assert.equal(headers['cache-control'], 'no-store');
        assertPageHeaders(headers, host);
      }
    }
  });

  it('pages may send files only to the store of incoming files, and nowhere without one', () => {
    /** @param {string[]} settings */
    const policies = (...settings) => {
      const { stdout, status } = spawnSync(
        'docker',
        [
          ...['run', '--rm', '--network', 'none', ...settings],
          ...['--env', `STAFF_HOST=${STAFF}`, '--env', `VISITOR_HOST=${VISITOR}`],
          ...['--volume', `${resolve('infra/caddy/Caddyfile')}:/etc/caddy/Caddyfile:ro`, IMAGE],
          ...['caddy', 'adapt', '--config', '/etc/caddy/Caddyfile'],
        ],
        { encoding: 'utf8' },
      );
      assert.equal(status, 0);
      const found = stdout.matchAll(/"Content-Security-Policy":\["([^"]+)"\]/g);
      return [...new Set([...found].map(([, policy]) => tidy(policy)))].sort();
    };
    /** @param {{ 'Content-Security-Policy': string }} headers */
    const policyOf = (headers) => headers['Content-Security-Policy'];
    const without = [policyOf(staffHeaders()), policyOf(visitorHeaders())].sort();
    const withStore = policyOf(visitorHeaders(STORE));
    const withRecords = policyOf(staffHeaders(RECORDS, STORE));
    assert.match(withStore, /connect-src 'self' https:\/\/invented-incoming\.[^ ;*]+;/);
    // Received files come from that store into frames, and nothing else does.
    assert.match(
      withRecords,
      /connect-src 'self' https:\/\/invented-incoming\.[^ ;*]+; frame-src https:\/\/invented-records\.[^ ;*]+;/,
    );
    assert.deepEqual(policies(), without);
    const empty = ['--env', 'INCOMING_ADDRESS=', '--env', 'RECORDS_ADDRESS='];
    assert.deepEqual(policies(...empty), without);
    const both = ['--env', `INCOMING_ADDRESS=${STORE}`, '--env', `RECORDS_ADDRESS=${RECORDS}`];
    assert.deepEqual(policies(...both), [withRecords, withStore].sort());
  });

  it('files of the app are kept by the browser, and a missing one is not a page', async () => {
    const found = await get(STAFF, '/assets/a.js');
    assert.equal(found.status, 200);
    assert.match(found.headers['cache-control'] ?? '', /immutable/);
    assertPageHeaders(found.headers);

    const missing = await get(STAFF, '/assets/missing.js');
    assert.equal(missing.status, 404);
    assert.equal(missing.headers['cache-control'], 'no-store');
    assertPageHeaders(missing.headers);
  });

  it('plain HTTP is sent on to HTTPS', async () => {
    const { status, headers } = await get(STAFF, '/x', { plain: true });
    assert.equal(status, 308);
    assert.equal(headers.location, `https://${STAFF}/x`);
  });
});

describe('the server behind the proxy', () => {
  it('hears only the address that the proxy saw (Q-47)', async () => {
    const honest = await get(STAFF, '/api/staff/x');
    const address = /X-Forwarded-For=([^|]*)/.exec(honest.body)?.[1];
    assert.match(address ?? '', /^[\da-f.:]+$/);

    const lie = '203.0.113.9';
    const { body } = await get(STAFF, '/api/staff/x', {
      headers: {
        'X-Forwarded-For': `${lie}, 10.0.0.1`,
        Forwarded: `for=${lie}`,
        'X-Real-IP': lie,
        'X-Client-IP': lie,
        'True-Client-IP': lie,
        'CF-Connecting-IP': lie,
      },
    });
    assert.equal(
      body,
      `host=${STAFF}|X-Forwarded-For=${address ?? ''}|Forwarded=|X-Real-IP=|X-Client-IP=|True-Client-IP=|CF-Connecting-IP=`,
    );
  });
});

describe('limits', () => {
  it('a page is compressed, and an answer of the server never', async () => {
    const headers = { 'Accept-Encoding': 'gzip' };
    assert.equal((await get(STAFF, '/', { headers })).headers['content-encoding'], 'gzip');
    const answer = await get(STAFF, '/api/staff/long', { headers });
    assert.ok(answer.body.length > 1000);
    assert.equal(answer.headers['content-encoding'], undefined);
  });

  it('the running version is not shown', async () => {
    const { status, headers } = await get(STAFF, '/api/staff/x');
    assert.equal(status, 200);
    assert.equal(headers['filesacross-version'], undefined);
  });

  it('a request that is too large is refused', async () => {
    const send = async (/** @type {number} */ size) =>
      (await get(STAFF, '/api/staff/read', { send: 'x'.repeat(size) })).status;
    assert.equal(await send(2_000_000), 200);
    // The proxy closes the connection when it refuses, and an answer can get lost when something is
    // still being sent then. It refuses a length that is announced at once, so nothing follows here.
    // Without one it counts to the end.
    assert.equal(await statusOf({ 'Content-Length': '2000001' }, ''), 413);
    assert.equal(await statusOf({ 'Transfer-Encoding': 'chunked' }, 'x'.repeat(2_000_001)), 413);
  });

  it('a scan of a form on paper has more time to arrive, and nothing else has', async () => {
    const of = '/api/staff/practices/slow/requests/slow';
    const [visitor, staff, ...others] = await Promise.all([
      readSlowly(VISITOR, '/api/visitor/links/slow/paper-form', 65_000),
      readSlowly(STAFF, `${of}/paper-form/look`, 65_000),
      readSlowly(STAFF, `${of}/paper-form/print`, 65_000),
      readSlowly(VISITOR, '/api/visitor/links/slow/signed-form', 65_000),
    ]);
    assert.deepEqual([visitor, staff], [LARGE, LARGE]);
    for (const read of others) {
      assert.ok(read < LARGE, 'another answer had as much time');
    }
  });

  it('whoever confirms or opens a scan can wait until the server has copied or compared it, and nobody else', async () => {
    const of = '/api/staff/practices/late/requests/late/paper-form';
    const started = Date.now();
    /** @param {string} host @param {string} path */
    const wait = async (host, path) => {
      const { status, body } = await get(host, path, { patience: 200_000 });
      return [status, body, Date.now() - started < LATE * 1000];
    };
    const scans = await Promise.all([
      wait(STAFF, `${of}/confirm`),
      wait(STAFF, `${of}/look`),
      wait(VISITOR, '/api/visitor/links/late/paper-form'),
      ...[wait(STAFF, `${of}/print`), wait(VISITOR, '/api/visitor/links/late/signed-form')],
    ]);
    assert.deepEqual(scans, [
      ...Array(3).fill([200, 'late', false]),
      ...Array(2).fill([504, '504', true]),
    ]);
  });

  it('a visitor who never finishes asking is cut off', async () => {
    const started = Date.now();
    const socket = connect(ports.http, '127.0.0.1');
    socket.on('error', () => undefined);
    socket.write(`GET / HTTP/1.1\r\nHost: ${STAFF}\r\n`);
    socket.resume();
    await once(socket, 'close');
    const seconds = (Date.now() - started) / 1000;
    assert.ok(seconds > 8 && seconds < 15, `cut off after ${seconds} seconds`);
  });
});

describe('an unknown host', () => {
  it('gets no page', async () => {
    assert.equal((await get('other.example', '/', { plain: true })).status, 404);
    assert.equal((await get('127.0.0.1', '/', { plain: true })).status, 404);
    // A known name for the connection, and another one inside it.
    assert.equal((await get('other.example', '/', { name: STAFF })).status, 404);
    await assert.rejects(get('other.example', '/'), /alert|EPROTO|ECONNRESET/);
  });
});

// Last, because it stops the server.
describe('the logs', () => {
  it('hold no token, query, header or full address, also when the server is down', async () => {
    const headers = { Cookie: `c=${TOKEN}`, Referer: `https://x/${TOKEN}`, Authorization: TOKEN };
    await get(VISITOR, `/u/${TOKEN}?code=${TOKEN}`, { headers });
    await get(VISITOR, `/api/visitor/links/${TOKEN}?code=${TOKEN}`, { headers });
    await get(VISITOR, `/assets/${TOKEN}`, { headers });
    // A scanned address, as a careless program would send it, and what the form asks for afterwards.
    const scanned = await get(VISITOR, `/?#form=${TOKEN}`, { headers });
    assert.equal(scanned.headers['cache-control'], 'no-store');
    // The link in the email to an old practice, and what its page asks for afterwards.
    const emailed = await get(VISITOR, `/upload#${TOKEN}`, { headers });
    assert.equal(emailed.body, page('secure-app'));
    assert.equal(emailed.headers['cache-control'], 'no-store');
    // The page sends the token in the body.
    const send = JSON.stringify({ token: TOKEN });
    const sending = { headers: { ...headers, 'Content-Type': 'application/json' }, send };
    assert.equal((await get(VISITOR, '/api/visitor/links/open', sending)).status, 200);
    await get(VISITOR, `/api/visitor/links/${FORM_ID}`, { headers });
    for (const path of ['resume', 'code', 'enter', 'active', 'leave']) {
      const { status } = await get(VISITOR, `/api/visitor/links/${FORM_ID}/${path}`, sending);
      assert.equal(status, 200);
    }
    // The same as a phone has it, and the call that uses the code, which goes in its body.
    await get(VISITOR, `/#form=${CODE}`);
    const used = await get(VISITOR, '/api/visitor/forms/open', {
      headers: { 'Content-Type': 'application/json' },
      send: JSON.stringify({ code: CODE }),
    });
    assert.equal(used.status, 200);
    for (const path of ['', '/active', '/date-of-birth', '/return', '/sign']) {
      await get(VISITOR, `/api/visitor/forms/${FORM_ID}${path}`, { headers });
    }
    // The website sends people on with a Reference, which the page takes and sends in a body.
    await get(VISITOR, `/#reference=${REFERENCE}`, { headers });
    for (const path of ['ask', 'enter']) {
      const { status } = await get(VISITOR, `/api/visitor/references/${path}`, {
        ...sending,
        send: JSON.stringify({ reference: REFERENCE, code: CODE }),
      });
      assert.equal(status, 200);
    }
    docker('stop', '--time', '1', SERVER);
    const down = await get(VISITOR, `/api/visitor/links/${TOKEN}`, { headers });
    assert.equal(down.status, 502);
    assertPageHeaders(down.headers, VISITOR);
    await get(VISITOR, `/${TOKEN}`, { plain: true, headers });

    const { stdout, stderr } = spawnSync('docker', ['logs', PROXY], { encoding: 'utf8' });
    const log = stdout + stderr;
    assert.doesNotMatch(log, new RegExp(TOKEN));
    assert.doesNotMatch(log, new RegExp(FORM_ID));
    assert.doesNotMatch(log, new RegExp(REFERENCE));
    // Not even a part of the code, or that there was one.
    for (let start = 0; start + 8 <= CODE.length; start++) {
      assert.ok(!log.includes(CODE.slice(start, start + 8)), 'a part of the code is in the log');
    }
    assert.doesNotMatch(log, /#|form=|reference=/);
    // Both were really written down.
    assert.match(log, /"method":"POST"[^}]*"uri":"\/api\/visitor\/-"/);
    // Only the network of a visitor is kept, and never its port.
    const requests = [...log.matchAll(/"request":\{[^}]*\}/g)].map(([request]) => request);
    assert.ok(requests.length > 5);
    for (const request of requests) {
      assert.match(request, /"remote_ip":"(\d+\.\d+\.\d+\.0|[\da-f:]+::)"/);
      assert.match(request, /"client_ip":"(\d+\.\d+\.\d+\.0|[\da-f:]+::)"/);
      assert.doesNotMatch(request, /remote_port/);
    }
    // They do say what happened.
    assert.match(log, /"uri":"\/api\/visitor\/-"/);
    assert.match(log, /"status":502/);
  });
});
