/** The program that writes one incoming file into the folder of the check, with a small stand-in for S3. */
import { spawn } from 'node:child_process';
import {
  chmodSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statfsSync,
  writeFileSync,
} from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

const FILE = '0190c1a0-0000-7000-8000-0000000000f1';
const CONTENT = 'Invented content';
const QUESTION = `fetch ${FILE} invented-tag ${CONTENT.length} 1000`;

/** @type {string} */
let folder;
/** @type {import('node:http').Server | undefined} */
let store;

beforeEach(() => {
  folder = mkdtempSync(join(tmpdir(), 'fetch-one-'));
});
afterEach(() => {
  store?.close();
  store = undefined;
  rmSync(folder, { recursive: true });
});

/** @param {import('node:http').RequestListener} answer */
async function start(answer) {
  const server = createServer(answer);
  store = server;
  await new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      resolve(undefined);
    });
  });
  return /** @type {import('node:net').AddressInfo} */ (server.address()).port;
}

/** @param {Record<string, string | number>} headers @param {string} body */
const gives =
  (headers = {}, body = CONTENT, status = 200) =>
  /** @type {import('node:http').RequestListener} */
  (_, answer) => {
    answer.writeHead(status, { ETag: '"invented-tag"', 'Content-Length': body.length, ...headers });
    answer.end(body);
  };

/** @param {string} question @param {number} port */
async function ask(question, port = 9, program = 'fetch-one', more = {}) {
  const run = spawn(`infra/server/bin/${program}`, {
    env: {
      PATH: process.env.PATH,
      CHECK_FOLDER: folder,
      INCOMING_ADDRESS: `http://127.0.0.1:${port}/invented-incoming`,
      INCOMING_KEY: 'INVENTEDKEY',
      INCOMING_SECRET: 'invented-secret',
      AWS_REGION: 'ap-southeast-2',
      ...more,
    },
  });
  let [said, complaint] = ['', ''];
  run.stdout.on('data', (part) => (said += String(part)));
  run.stderr.on('data', (part) => (complaint += String(part)));
  run.stdin.end(`${question}\n`);
  await new Promise((resolve) => run.on('close', resolve));
  // Neither a file nor an address may get into the log.
  expect(complaint).not.toMatch(/0190c1a0|127\.0\.0\.1|INVENTEDKEY|invented-tag|X-Amz/);
  return { said: said.trimEnd(), complaint };
}

describe('the fetching of a file for its check', () => {
  it('writes exactly the file that was scanned, and nothing else is there', async () => {
    writeFileSync(join(folder, 'left'), 'of an earlier one');
    mkdirSync(join(folder, 'more'));
    writeFileSync(join(folder, 'more', 'left'), 'too');
    /** @type {unknown} */
    let asked;
    const port = await start((question, answer) => {
      asked = [question.method, question.url?.split('?')[0], question.headers['if-match']];
      gives()(question, answer);
    });
    expect((await ask(QUESTION, port)).said).toBe('ok');
    expect(asked).toEqual(['GET', `/invented-incoming/${FILE}`, '"invented-tag"']);
    expect(readdirSync(folder)).toEqual([FILE]);
    expect(readFileSync(join(folder, FILE), 'utf8')).toBe(CONTENT);
    expect((await ask('empty')).said).toBe('ok');
    expect(readdirSync(folder)).toEqual([]);
  });

  it.each(
    /** @type {[string, import('node:http').RequestListener, string][]} */ ([
      ['is gone', gives({}, '<Error/>', 404), 'missing'],
      ['is another object now', gives({}, '<Error/>', 412), 'missing'],
      ['can not be had', gives({}, '<Error/>', 403), 'failed'],
      ['is another object than asked for', gives({ ETag: '"another"' }), 'wrong'],
      ['is shorter', gives({}, CONTENT.slice(1)), 'wrong'],
      ['is longer', gives({}, `${CONTENT}!`), 'wrong'],
      [
        // The store went away, which says nothing about the file.
        'ends too early',
        (_, answer) => {
          answer.writeHead(200, { ETag: '"invented-tag"', 'Content-Length': CONTENT.length });
          answer.write(CONTENT.slice(1));
          setTimeout(() => answer.destroy(), 100);
        },
        'failed',
      ],
    ]),
  )('leaves nothing when the file %s', async (_, answer, says) => {
    expect((await ask(QUESTION, await start(answer))).said).toBe(says);
    expect(readdirSync(folder)).toEqual([]);
  });

  it('says when a file comes too slowly, and that it is not the store that is away', async () => {
    const short = { CHECK_FETCH_SECONDS: '2' };
    const slow = await start((_, answer) => {
      answer.writeHead(200, { ETag: '"invented-tag"', 'Content-Length': CONTENT.length });
      const timer = setInterval(() => answer.write('I'), 300);
      answer.on('close', () => {
        clearInterval(timer);
      });
    });
    expect((await ask(QUESTION, slow, 'fetch-one', short)).said).toBe('late');
    expect(readdirSync(folder)).toEqual([]);
    store?.close();
    const silent = await start(() => undefined);
    expect((await ask(QUESTION, silent, 'fetch-one', short)).said).toBe('failed');
  });

  it('leaves 2 GB of the disk free, besides what the file needs', async () => {
    const { bavail, bsize } = statfsSync(folder);
    // Something else can write at the same time, so this is right in the middle.
    const room = Math.max(0, bavail * bsize - 1024 ** 3);
    const port = await start(gives());
    expect((await ask(`fetch ${FILE} invented-tag 16 ${room}`, port)).said).toBe('no-room');
  });

  it('asks nothing when the disk has not enough room', async () => {
    let times = 0;
    const port = await start((question, answer) => {
      times++;
      gives()(question, answer);
    });
    expect((await ask(`fetch ${FILE} invented-tag 16 9999999999999`, port)).said).toBe('no-room');
    expect(times).toBe(0);
    expect(readdirSync(folder)).toEqual([]);
  });

  it.each([
    '',
    'fetch',
    `fetch ../${FILE} invented-tag 16 1`,
    `fetch ${FILE} invented"tag 16 1`,
    `fetch ${FILE} invented-tag 0 1`,
    `fetch ${FILE} invented-tag -1 1`,
    `fetch ${FILE} invented-tag 16 1 more`,
    `read ${FILE}`,
    'empty all',
  ])('refuses the question "%s"', async (question) => {
    const { said, complaint } = await ask(question);
    expect(said).toBe('failed');
    expect(complaint).toBe('this is not a question\n');
  });

  it('is the only program that can: the one for uploads still refuses', async () => {
    const port = await start(gives());
    for (const what of [`fetch ${FILE} invented-tag 16 1000`, `read ${FILE}`, `get ${FILE}`]) {
      expect((await ask(what, port, 'upload-one')).said).toBe('failed');
    }
    expect(existsSync(join(folder, FILE))).toBe(false);
  });

  it('says so when it can write nothing', async () => {
    chmodSync(folder, 0o500);
    try {
      expect((await ask(QUESTION, await start(gives()))).said).toBe('failed');
    } finally {
      chmodSync(folder, 0o700);
    }
  });
});
