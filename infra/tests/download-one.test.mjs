/**
 * The program that gives out the address of one received file, with a small stand-in for S3. What a real
 * store makes of such an address is tried in LocalUploadStoreTest, and the signature with Amazon's own
 * example in upload-one.test.mjs, because it is the same function.
 */
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { afterEach, describe, expect, it } from 'vitest';
import { sign } from '../upload-test/s3.mjs';

const FILE = '0190c1a0-0000-7000-8000-0000000000f1';
const SAVED_AS = '7KQ-4TX-2.pdf';
const LINK = `link ${FILE} 16 ${SAVED_AS}`;
const ACCESS = { key: 'INVENTEDKEY', secret: 'invented-secret' };

/** @type {import('node:http').Server | undefined} */
let store;
/** @type {{ method?: string, address: URL }[]} */
let questions = [];

afterEach(() => {
  store?.closeAllConnections();
  store?.close();
  store = undefined;
});

/** @param {number} [status] nothing at all without it @param {number} [size] of the file */
async function start(status, size = 16) {
  questions = [];
  const server = createServer((question, answer) => {
    questions.push({
      method: question.method ?? '',
      address: new URL(question.url ?? '', `http://${question.headers.host ?? ''}`),
    });
    if (status !== undefined) {
      answer.writeHead(status, { 'content-length': String(size) });
      answer.end();
    }
  });
  store = server;
  await new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      resolve(undefined);
    });
  });
  return /** @type {import('node:net').AddressInfo} */ (server.address()).port;
}

/** @param {string} input @param {number} [port] @param {boolean} [ends] or says nothing more and stays */
async function ask(input, port = 9, ends = true) {
  const run = spawn('infra/server/bin/download-one', {
    env: {
      PATH: process.env.PATH,
      INCOMING_ADDRESS: `http://127.0.0.1:${port}/invented-incoming`,
      RECORDS_ADDRESS: `http://127.0.0.1:${port}/invented-records`,
      INCOMING_KEY: ACCESS.key,
      INCOMING_SECRET: ACCESS.secret,
      AWS_REGION: 'ap-southeast-2',
    },
  });
  let [said, complaint] = ['', ''];
  run.stdout.on('data', (part) => (said += String(part)));
  run.stderr.on('data', (part) => (complaint += String(part)));
  if (ends) {
    run.stdin.end(input);
  } else {
    run.stdin.write(input);
  }
  await new Promise((resolve) => run.on('close', resolve));
  // Neither a file nor an address may get into the log.
  expect(complaint).not.toMatch(/0190c1a0|7KQ|127\.0\.0\.1|INVENTEDKEY|invented-|X-Amz/);
  return { said: said.trimEnd(), complaint };
}

describe('the address of a received file', () => {
  it('works for 60 seconds, for this file only, and always saves it', async () => {
    const port = await start(200);
    const { said, complaint } = await ask(`${LINK}\n`, port);
    expect(complaint).toBe('');
    expect(said).toMatch(/^ok http:\/\/\S+$/);
    const address = new URL(said.slice(3));
    expect(address.pathname).toBe(`/invented-records/${FILE}`);
    const query = Object.fromEntries(address.searchParams);
    expect(query).toMatchObject({
      'X-Amz-Expires': '60',
      'X-Amz-SignedHeaders': 'host',
      'response-content-disposition': `attachment; filename="${SAVED_AS}"`,
      'response-content-type': 'application/octet-stream',
      'response-cache-control': 'no-store',
    });
    // All of it is in the signature, which a second program makes in the same way.
    const [, year, month, day, hour, minute, second] =
      /^(\d{4})(\d\d)(\d\d)T(\d\d)(\d\d)(\d\d)Z$/.exec(query['X-Amz-Date'] ?? '') ?? [];
    const now = new Date(
      `${year ?? ''}-${month ?? ''}-${day ?? ''}T${hour ?? ''}:${minute ?? ''}:${second ?? ''}Z`,
    );
    const theirs = sign(
      {
        address: `http://127.0.0.1:${port}/invented-records`,
        region: 'ap-southeast-2',
        access: ACCESS,
      },
      'GET',
      FILE,
      {
        query: Object.fromEntries(
          Object.entries(query).filter(([name]) => name.startsWith('response-')),
        ),
        seconds: 60,
        now,
      },
    );
    expect(query['X-Amz-Signature']).toBe(new URL(theirs).searchParams.get('X-Amz-Signature'));
  });

  it('is only given out after a question for the file itself, and nothing of it is read', async () => {
    await ask(`${LINK}\n`, await start(200));
    expect(questions.map(({ method, address }) => [method, address.pathname])).toEqual([
      ['HEAD', `/invented-records/${FILE}`],
    ]);
  });

  it.each(
    /** @type {[string, number | undefined, number, string][]} */ ([
      ['is not there', 404, 0, 'missing'],
      ['has another size', 200, 15, 'missing'],
      ['can not be read', 403, 0, 'failed'],
      ['can not be had now', 503, 0, 'failed'],
      ['is somewhere else', 307, 16, 'failed'],
    ]),
  )('is not given out when the file %s', async (_, status, size, expected) => {
    expect((await ask(`${LINK}\n`, await start(status, size))).said).toBe(expected);
  });

  it('is not given out when the store says nothing, and that ends in time', async () => {
    const before = Date.now();
    const { said, complaint } = await ask(`${LINK}\n`, await start());
    expect(said).toBe('failed');
    expect(complaint).not.toBe('');
    // filesacross-downloads@.service ends it later than that, which would be no answer.
    expect(Date.now() - before).toBeLessThan(11_000);
  }, 20_000);

  it.each(['', LINK])('keeps no place for somebody who says %j and then nothing', async (start) => {
    const before = Date.now();
    expect((await ask(start, 9, false)).said).toBe('failed');
    expect(Date.now() - before).toBeLessThan(4000);
  });

  it('is not given out when nothing listens', async () => {
    expect((await ask(`${LINK}\n`)).said).toBe('failed');
  });

  it.each([
    '\n',
    'link\n',
    LINK,
    `link ../${FILE} 16 ${SAVED_AS}\n`,
    `link ${FILE.toUpperCase()} 16 ${SAVED_AS}\n`,
    `link ${FILE} 0 ${SAVED_AS}\n`,
    `link ${FILE} -1 ${SAVED_AS}\n`,
    `link ${FILE} 16\n`,
    `link ${FILE} 16 ${SAVED_AS} more\n`,
    `link ${FILE} 16 Patient Name.pdf\n`,
    `link ${FILE} 16 record.pdf\n`,
    `link ${FILE} 16 7KQ-4TX-2.pdf"; x="\n`,
    `link ${FILE} 16 7KQ-4TX-2.pdf\r\n`,
    `link ${FILE} 16 ../7KQ-4TX-2.pdf\n`,
    `remove ${FILE}\n`,
    `${LINK}${'x'.repeat(600)}\n`,
  ])('is not given out for %j', async (question) => {
    const port = await start(200);
    expect((await ask(question, port)).said).toBe('failed');
    expect(questions).toEqual([]);
  });

  it.each([
    `link ${FILE} 1 7KQ-4TX-1.bin\n`,
    `link ${FILE} 1 7KQ-4TX-round2-31.jpeg\n`,
    `link ${FILE} 1 7KQ-4TX-round2147483647-2147483647.pdf\n`,
  ])('is given out for %j', async (question) => {
    expect((await ask(question, await start(200, 1))).said).toMatch(/^ok /);
  });
});
