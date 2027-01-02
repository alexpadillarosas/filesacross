/** The program that sums up, keeps and gives one scan of a form on paper, with a small stand-in for S3. */
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import { afterEach, describe, expect, it } from 'vitest';

const SCAN = '0190c1a0-0000-7000-8000-0000000000f1';
const KEPT = '0190c1a0-0000-7000-8000-0000000000f2';
/** With every byte, also those that end a line. */
const CONTENT = Buffer.from(Array.from({ length: 200_000 }, (_, place) => place % 256));
const SIZE = CONTENT.length;
/** @param {Buffer} content */
const sumOf = (content) => createHash('sha256').update(content).digest('hex');
const SUM = sumOf(CONTENT);
/** As long, and another one. */
const OTHER = Buffer.from(CONTENT);
OTHER[SIZE - 1] = 1;

const SUM_UP = `sum ${SCAN} invented-tag`;
const KEEP = `keep ${SCAN} invented-tag ${KEPT} ${SIZE} ${SUM}`;
const GIVE_INCOMING = `give incoming ${SCAN} invented-tag ${SIZE}`;
const GIVE_EVIDENCE = `give evidence ${KEPT} ${SUM} ${SIZE}`;

/**
 * @typedef {{ method: string, path: string, headers: import('node:http').IncomingHttpHeaders, body: Buffer }} Asked
 */
/** @typedef {(asked: Asked, answer: import('node:http').ServerResponse) => void} Answers */

/** @type {import('node:http').Server | undefined} */
let store;
/** @type {Asked[]} */
let questions;

afterEach(() => {
  store?.closeAllConnections();
  store?.close();
  store = undefined;
});

/** @param {Answers} answers */
async function start(answers) {
  questions = [];
  const server = createServer((question, answer) => {
    /** @type {Buffer[]} */
    const parts = [];
    question.on('data', (/** @type {Buffer} */ part) => parts.push(part));
    question.on('end', () => {
      const asked = {
        method: question.method ?? '',
        path: question.url?.split('?')[0] ?? '',
        headers: question.headers,
        body: Buffer.concat(parts),
      };
      questions.push(asked);
      answers(asked, answer);
    });
  });
  store = server;
  await new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      resolve(undefined);
    });
  });
  return /** @type {import('node:net').AddressInfo} */ (server.address()).port;
}

/** @param {Buffer} [content] @param {Record<string, string | number>} [headers] @returns {Answers} */
const gives =
  (content = CONTENT, headers = { ETag: '"invented-tag"' }) =>
  ({ method }, answer) => {
    answer.writeHead(200, {
      ...headers,
      ...(method === 'GET' && { 'Content-Length': content.length }),
    });
    answer.end(method === 'GET' ? content : '');
  };
/** @param {number} status @param {string} code @returns {Answers} */
const refuses = (status, code) => (_, answer) => {
  answer.writeHead(status);
  answer.end(`<Error><Code>${code}</Code></Error>`);
};
/** @param {Answers} read @param {Answers} write @returns {Answers} */
const each = (read, write) => (asked, answer) => {
  (asked.method === 'GET' ? read : write)(asked, answer);
};

/** @param {string} question @param {number} [port] @param {Record<string, string>} [more] */
async function ask(question, port = 9, more = {}) {
  const run = spawn('infra/server/bin/paper-one', {
    env: {
      PATH: process.env.PATH,
      INCOMING_ADDRESS: `http://127.0.0.1:${port}/invented-incoming`,
      EVIDENCE_ADDRESS: `http://127.0.0.1:${port}/invented-evidence`,
      INCOMING_KEY: 'INVENTEDKEY',
      INCOMING_SECRET: 'invented-secret',
      AWS_REGION: 'ap-southeast-2',
      ...more,
    },
  });
  /** @type {Buffer[]} */
  const parts = [];
  let complaint = '';
  run.stdout.on('data', (/** @type {Buffer} */ part) => parts.push(part));
  run.stderr.on('data', (part) => (complaint += String(part)));
  run.stdin.end(`${question}\n`);
  const code = await new Promise((resolve) => run.on('close', resolve));
  // Neither a file nor an address may get into the log.
  expect(complaint).not.toMatch(
    /0190c1a0|127\.0\.0\.1|INVENTEDKEY|invented-|another-tag|amazonaws|X-Amz/,
  );
  const said = Buffer.concat(parts);
  const end = said.indexOf('\n');
  return {
    code,
    complaint,
    line: said.subarray(0, end).toString(),
    rest: said.subarray(end + 1),
  };
}

describe('the sum of a scan', () => {
  it('is that of exactly the file that was scanned', async () => {
    const { line, rest, complaint } = await ask(SUM_UP, await start(gives()));
    expect([line, rest.length, complaint]).toEqual([`ok ${SIZE} ${SUM}`, 0, '']);
    expect(questions).toHaveLength(1);
    expect(questions[0]).toMatchObject({
      method: 'GET',
      path: `/invented-incoming/${SCAN}`,
      headers: { 'if-match': '"invented-tag"' },
    });
  });

  it.each(
    /** @type {[string, Answers, string][]} */ ([
      ['is another one by now', refuses(412, 'PreconditionFailed'), 'missing'],
      ['is gone', refuses(404, 'NoSuchKey'), 'missing'],
      ['can not be had', refuses(403, 'AccessDenied'), 'failed'],
      ['comes without a tag', gives(CONTENT, {}), 'failed'],
      ['comes with an empty tag', gives(CONTENT, { ETag: '""' }), 'failed'],
      ['comes with another tag', gives(CONTENT, { ETag: '"another-tag"' }), 'failed'],
      ['is empty', gives(Buffer.alloc(0)), 'failed'],
      ['is longer than any scan', gives(Buffer.alloc(30 * 1024 * 1024 + 1)), 'failed'],
      [
        'says no size',
        (_, answer) => {
          answer.writeHead(200, { ETag: '"invented-tag"', 'Transfer-Encoding': 'chunked' });
          answer.end(CONTENT);
        },
        'failed',
      ],
      [
        'breaks off',
        (_, answer) => {
          answer.writeHead(200, { ETag: '"invented-tag"', 'Content-Length': SIZE });
          answer.write(CONTENT.subarray(0, 1000), () => answer.destroy());
        },
        'failed',
      ],
    ]),
  )('is not made when it %s', async (_, answers, expected) => {
    expect((await ask(SUM_UP, await start(answers))).line).toBe(expected);
  });

  it('gives up in time when the store says nothing', async () => {
    const port = await start(() => undefined);
    const { line, complaint } = await ask(SUM_UP, port, { PAPER_SECONDS: '1' });
    expect(line).toBe('failed');
    expect(complaint).not.toBe('');
  });

  it('fails when nothing listens', async () => {
    expect((await ask(SUM_UP)).line).toBe('failed');
  });
});

describe('a scan that is kept', () => {
  it('goes to the signed forms under its new name, with its sum, and never in the place of another', async () => {
    expect((await ask(KEEP, await start(gives()))).line).toBe('ok');
    const [read, write, ...others] = questions;
    expect(others).toEqual([]);
    expect(read).toMatchObject({
      method: 'GET',
      path: `/invented-incoming/${SCAN}`,
      headers: { 'if-match': '"invented-tag"' },
    });
    expect(write).toMatchObject({
      method: 'PUT',
      path: `/invented-evidence/${KEPT}`,
      headers: {
        'content-length': String(SIZE),
        'if-none-match': '*',
        'x-amz-checksum-sha256': Buffer.from(SUM, 'hex').toString('base64'),
      },
    });
    expect(write?.body.equals(CONTENT)).toBe(true);
  });

  it.each(
    /** @type {[string, Answers, string][]} */ ([
      ['is another one by now', refuses(412, 'PreconditionFailed'), ''],
      ['is gone', refuses(404, 'NoSuchKey'), ''],
      ['has another size', gives(CONTENT.subarray(1)), ''],
      [
        'has a name that is taken',
        each(gives(), refuses(412, 'PreconditionFailed')),
        'Amazon S3 refused: 412 PreconditionFailed\n',
      ],
      [
        'has another sum',
        each(gives(), refuses(400, 'BadDigest')),
        'Amazon S3 refused: 400 BadDigest\n',
      ],
      [
        'fails after the store said that all is well',
        each(gives(), (_, answer) => answer.end('<Error><Code>InternalError</Code></Error>')),
        'Amazon S3 refused: 200 InternalError\n',
      ],
    ]),
  )('is never said to be there when it %s', async (_, answers, expected) => {
    const { line, complaint } = await ask(KEEP, await start(answers));
    expect(line).toBe('failed');
    expect(complaint).toContain(expected);
    if (!expected) {
      expect(questions.filter(({ method }) => method === 'PUT')).toEqual([]);
    }
  });
});

describe('a scan that goes out', () => {
  it('comes whole from where it arrived', async () => {
    const { line, rest, code } = await ask(GIVE_INCOMING, await start(gives()));
    expect([line, code]).toEqual([`ok ${SIZE}`, 0]);
    expect(rest.equals(CONTENT)).toBe(true);
    expect(questions[0]?.headers['if-match']).toBe('"invented-tag"');
  });

  it('is never longer than it was said to be', async () => {
    const { line, rest } = await ask(
      `${GIVE_INCOMING.slice(0, -1)}1`.replace(/\d+$/, '1000'),
      await start(gives()),
    );
    expect([line, rest.length]).toEqual(['failed', 0]);
  });

  it('is compared whole before its first byte, and then only the same one is given', async () => {
    const { line, rest } = await ask(GIVE_EVIDENCE, await start(gives()));
    expect(line).toBe(`ok ${SIZE}`);
    expect(rest.equals(CONTENT)).toBe(true);
    expect(questions.map(({ path, headers }) => [path, headers['if-match']])).toEqual([
      [`/invented-evidence/${KEPT}`, undefined],
      [`/invented-evidence/${KEPT}`, '"invented-tag"'],
    ]);
  });

  it.each(
    /** @type {[string, () => Answers][]} */ ([
      ['was changed and is as long', () => gives(OTHER)],
      ['is shorter', () => gives(CONTENT.subarray(1))],
      ['is gone', () => refuses(404, 'NoSuchKey')],
      [
        'is exchanged while it is compared',
        () => {
          let times = 0;
          return (asked, answer) => {
            times += 1;
            (times === 1 ? gives() : refuses(412, 'PreconditionFailed'))(asked, answer);
          };
        },
      ],
    ]),
  )('never begins when it %s', async (_, answers) => {
    const { line, rest } = await ask(GIVE_EVIDENCE, await start(answers()));
    expect([line, rest.length]).toEqual(['changed', 0]);
  });

  it('never begins without a tag to ask for it again', async () => {
    const { line, rest } = await ask(GIVE_EVIDENCE, await start(gives(CONTENT, {})));
    expect([line, rest.length]).toEqual(['failed', 0]);
  });

  it('says nothing more once it has begun, so that nobody takes that for the rest', async () => {
    const port = await start((_, answer) => {
      answer.writeHead(200, { ETag: '"invented-tag"', 'Content-Length': SIZE });
      answer.write(CONTENT.subarray(0, 1000), () => answer.destroy());
    });
    const { line, rest, code } = await ask(GIVE_INCOMING, port);
    expect([line, code]).toEqual([`ok ${SIZE}`, 1]);
    expect(rest.length).toBeLessThanOrEqual(1000);
    expect(CONTENT.subarray(0, rest.length).equals(rest)).toBe(true);
  });

  it('has more time the longer it is, and nothing else has', async () => {
    const code = `
import importlib.machinery, sys, types
sys.dont_write_bytecode = True
one = types.ModuleType('one'); one.__file__ = 'infra/server/bin/paper-one'
importlib.machinery.SourceFileLoader('one', one.__file__).exec_module(one)
for question in sys.argv[1:]: print(one.longest(question))`;
    const most = 30 * 1024 * 1024;
    const run = spawn('python3', [
      '-c',
      code,
      SUM_UP,
      KEEP,
      `give incoming ${SCAN} invented-tag 99999`,
      `give incoming ${SCAN} invented-tag ${most}`,
      `give evidence ${KEPT} ${SUM} ${most}`,
      `give evidence ${KEPT} ${SUM} 999999999`,
      `give evidence ${KEPT} ${SUM} many`,
      'give ',
    ]);
    let said = '';
    run.stdout.on('data', (part) => (said += String(part)));
    await new Promise((resolve) => run.on('close', resolve));
    expect(said.trim().split('\n').map(Number)).toEqual([30, 30, 30, 344, 344, 344, 30, 30]);
  });
});

describe('the program', () => {
  it.each([
    '',
    'sum',
    `sum ../${SCAN} invented-tag`,
    `sum ${SCAN}`,
    `sum ${SCAN.toUpperCase()} invented-tag`,
    `sum ${SCAN} invented"tag`,
    `keep ${SCAN} invented-tag ${KEPT} 0 ${SUM}`,
    `keep ${SCAN} invented-tag ${KEPT} ${SIZE} ${SUM.slice(1)}`,
    `keep ${SCAN} invented-tag ../${KEPT} ${SIZE} ${SUM}`,
    `give ${SCAN} invented-tag ${SIZE}`,
    `give incoming ${SCAN} invented-tag -1`,
    `give evidence ${KEPT} invented-tag ${SIZE}`,
    `give evidence ${KEPT} ${SUM} ${SIZE} more`,
    `remove ${KEPT}`,
  ])('is never asked "%s"', async (question) => {
    const { line, complaint } = await ask(question, await start(gives()));
    expect(line).toBe('failed');
    expect(complaint).toBe('this is not a question\n');
    expect(questions).toEqual([]);
  });

  it('asks only with a signed address, and never with a header that holds a key', async () => {
    for (const question of [SUM_UP, KEEP, GIVE_INCOMING, GIVE_EVIDENCE]) {
      await ask(question, await start(gives()));
      for (const { headers } of questions) {
        expect(headers).not.toHaveProperty('authorization');
      }
      store?.close();
    }
  });
});
