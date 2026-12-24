/**
 * Tries infra/caddy/Caddyfile in the real Caddy. A second Caddy beside it takes the place of the
 * server, and answers with what the proxy sent it. Run with: node --test infra/tests/proxy.check.mjs
 */
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { setTimeout as pause } from 'node:timers/promises';
import { parse } from 'yaml';
import { PAGE_HEADERS } from '../../config/page-headers.ts';

// Caddy makes its own certificates for these names, and asks nobody for one.
const STAFF = 'app.localhost';
const VISITOR = 'secure.localhost';
const TOKEN = 'invented-token-5f2c';
const PROXY = `filesacross-proxy-check-${process.pid}`;
const SERVER = `${PROXY}-server`;

/** @type {{ services: { caddy: { image: string } } }} */
const compose = parse(readFileSync('infra/tests/compose.yaml', 'utf8'));
const IMAGE = compose.services.caddy.image;
const FORWARDED = ['X-Forwarded-For', 'Forwarded', 'X-Real-IP', 'X-Client-IP', 'True-Client-IP'];

/** @type {string} */
let folder;
/** @type {Record<'http' | 'https', number>} */
let ports;

/** @param {string[]} command */
const docker = (...command) => execFileSync('docker', command, { encoding: 'utf8' });

/**
 * @param {string} host
 * @param {string} path
 * @param {{ headers?: Record<string, string>, plain?: boolean, name?: string }} [options]
 * @returns {Promise<{ status: number, headers: import('node:http').IncomingHttpHeaders, body: string }>}
 */
function get(host, path, { headers = {}, plain = false, name = host } = {}) {
  const options = {
    host: '127.0.0.1',
    port: plain ? ports.http : ports.https,
    path,
    headers: { host, ...headers },
    agent: false,
    timeout: 5000,
  };
  return new Promise((done, failed) => {
    const question = plain
      ? httpRequest(options)
      : httpsRequest({ ...options, servername: name, rejectUnauthorized: false });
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
    question.end();
  });
}

/** @param {import('node:http').IncomingHttpHeaders} headers */
function assertPageHeaders(headers) {
  for (const [name, value] of Object.entries(PAGE_HEADERS)) {
    assert.equal(headers[name.toLowerCase()], value, name);
  }
}

before(async () => {
  folder = mkdtempSync(join(tmpdir(), 'filesacross-proxy-'));
  chmodSync(folder, 0o755);
  for (const app of ['staff-app', 'secure-app']) {
    mkdirSync(join(folder, app, 'assets'), { recursive: true });
    writeFileSync(join(folder, app, 'index.html'), `page of ${app}`);
    writeFileSync(join(folder, app, 'assets', 'a.js'), 'script');
  }
  const heard = FORWARDED.map((name) => `${name}={header.${name}}`).join('|');
  writeFileSync(
    join(folder, 'Server'),
    `{\n\tadmin off\n}\nhttp://:18080 {\n\trespond "host={host}|${heard}"\n}\n`,
  );
  docker(
    ...['run', '--detach', '--name', PROXY, '--tmpfs', '/run/caddy'],
    ...['--publish', '127.0.0.1::80', '--publish', '127.0.0.1::443'],
    ...['--env', `STAFF_HOST=${STAFF}`, '--env', `VISITOR_HOST=${VISITOR}`],
    ...['--volume', `${folder}:/opt/filesacross/current:ro`],
    ...['--volume', `${resolve('infra/caddy/Caddyfile')}:/etc/caddy/Caddyfile:ro`, IMAGE],
  );
  docker(
    ...['run', '--detach', '--name', SERVER, '--network', `container:${PROXY}`],
    ...['--volume', `${join(folder, 'Server')}:/etc/caddy/Caddyfile:ro`, IMAGE],
  );
  /** @param {string} port */
  const published = (port) => Number(docker('port', PROXY, port).trim().split(':').pop());
  ports = { http: published('80'), https: published('443') };

  for (let tries = 0; ; tries++) {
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
  spawnSync('docker', ['rm', '--force', '--volumes', SERVER, PROXY]);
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
        assert.equal(body, `page of ${app}`);
        assert.equal(headers['cache-control'], 'no-store');
        assertPageHeaders(headers);
      }
    }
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
      },
    });
    assert.equal(
      body,
      `host=${STAFF}|X-Forwarded-For=${address ?? ''}|Forwarded=|X-Real-IP=|X-Client-IP=|True-Client-IP=`,
    );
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
    docker('stop', '--time', '1', SERVER);
    const down = await get(VISITOR, `/api/visitor/links/${TOKEN}`, { headers });
    assert.equal(down.status, 502);
    assertPageHeaders(down.headers);
    await get(VISITOR, `/${TOKEN}`, { plain: true, headers });

    const { stdout, stderr } = spawnSync('docker', ['logs', PROXY], { encoding: 'utf8' });
    const log = stdout + stderr;
    assert.doesNotMatch(log, new RegExp(TOKEN));
    // They do say what happened.
    assert.match(log, /"uri":"\/api\/visitor\/-"/);
    assert.match(log, /"status":502/);
  });
});
