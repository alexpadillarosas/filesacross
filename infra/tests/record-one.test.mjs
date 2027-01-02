/** The program that copies one checked file to the store of the Records, with a small stand-in for S3. */
import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { afterEach, describe, expect, it } from 'vitest';

const FILE = '0190c1a0-0000-7000-8000-0000000000f1';
const COPY = `copy ${FILE} invented-tag 16`;
const FIND = `find ${FILE}`;
const REMOVE = `remove ${FILE}`;
const LOCK = `lock ${FILE}`;

/** @typedef {{ method?: string, path?: string, headers: import('node:http').IncomingHttpHeaders }} Asked */
/** @typedef {(asked: Asked) => [number, string] | undefined} Answers */

/** @type {import('node:http').Server | undefined} */
let store;
/** @type {Asked[]} */
let questions;

afterEach(() => {
  store?.closeAllConnections();
  store?.close();
  store = undefined;
});

/** @param {Answers} answers nothing at all when it gives nothing */
async function start(answers) {
  questions = [];
  const server = createServer((question, answer) => {
    const asked = {
      method: question.method ?? '',
      path: question.url?.split('?')[0] ?? '',
      headers: question.headers,
    };
    questions.push(asked);
    const says = answers(asked);
    if (says) {
      answer.writeHead(says[0]);
      answer.end(says[1]);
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

const COPIED = '  <CopyObjectResult><ETag>"another-tag"</ETag></CopyObjectResult>';

/** @param {number} [size] of the file that lies there, which is none without it @param {string} [key] */
const listed = (size, key = FILE) =>
  size === undefined
    ? '<R/>'
    : `<R><Contents><Key>${key}</Key><Size>${size}</Size><ETag>"another-tag"</ETag></Contents></R>`;

/** @param {[number, string]} first @param {string} then what the list says afterwards @returns {Answers} */
const says = (first, then) => (asked) => (asked.method === 'GET' ? [200, then] : first);

/** @param {string} question @param {number} port */
async function ask(question, port = 9, more = {}) {
  const run = spawn('infra/server/bin/record-one', {
    env: {
      PATH: process.env.PATH,
      INCOMING_ADDRESS: `http://127.0.0.1:${port}/invented-incoming`,
      RECORDS_ADDRESS: `http://127.0.0.1:${port}/invented-records`,
      LOCKED_ADDRESS: `http://127.0.0.1:${port}/invented-locked`,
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
  expect(complaint).not.toMatch(
    /0190c1a0|127\.0\.0\.1|INVENTEDKEY|invented-|another-tag|amazonaws|X-Amz/,
  );
  return { said: said.trimEnd(), complaint };
}

describe('the copy of a checked file to the store of the Records', () => {
  it('is made by the store itself, of exactly the file that was scanned', async () => {
    const port = await start(says([200, COPIED], listed(16)));
    expect((await ask(COPY, port)).said).toBe('ok');
    const [copy, list, ...others] = questions;
    expect(others).toEqual([]);
    expect(copy).toMatchObject({
      method: 'PUT',
      path: `/invented-records/${FILE}`,
      headers: {
        'content-length': '0',
        'x-amz-copy-source': `invented-incoming/${FILE}`,
        'x-amz-copy-source-if-match': '"invented-tag"',
        'x-amz-tagging-directive': 'REPLACE',
      },
    });
    expect(list).toMatchObject({ method: 'GET', path: '/invented-records/' });
  });

  it('is looked for without a question for the file itself', async () => {
    const port = await start(says([500, ''], listed(16)));
    expect((await ask(FIND, port)).said).toBe('found 16');
    expect(questions).toHaveLength(1);
    expect(questions[0]).toMatchObject({ method: 'GET', path: '/invented-records/' });
  });

  it('is missing when only another file begins with its name', async () => {
    const port = await start(says([500, ''], listed(16, `${FILE}0`)));
    expect((await ask(FIND, port)).said).toBe('missing');
  });

  it('is never missing only because the store refuses to answer', async () => {
    const port = await start(() => [403, '<Error><Code>AccessDenied</Code></Error>']);
    expect((await ask(FIND, port)).said).toBe('failed');
  });

  it('names the store as Amazon S3 wants it, where the name is in front of the address', async () => {
    const code = `
import importlib.machinery, sys, types
sys.dont_write_bytecode = True
one = types.ModuleType('one'); one.__file__ = 'infra/server/bin/record-one'
importlib.machinery.SourceFileLoader('one', one.__file__).exec_module(one)
for address in sys.argv[1:]: print(one.place_of(address))`;
    const run = spawn('python3', [
      '-c',
      code,
      'https://invented-incoming-1a2b.s3.ap-southeast-2.amazonaws.com',
      'https://127.0.0.1:24333/incoming',
    ]);
    let said = '';
    run.stdout.on('data', (part) => (said += String(part)));
    await new Promise((resolve) => run.on('close', resolve));
    expect(said).toBe('invented-incoming-1a2b\nincoming\n');
  });

  it.each(
    /** @type {[string, Answers, string][]} */ ([
      [
        'was exchanged',
        says([412, '<Error><Code>PreconditionFailed</Code></Error>'], ''),
        'changed',
      ],
      ['is gone', says([404, '<Error><Code>NoSuchKey</Code></Error>'], ''), 'missing'],
      // This is about the store, and not about the file.
      ['has no store', says([404, '<Error><Code>NoSuchBucket</Code></Error>'], ''), 'failed'],
      ['can not be had', says([403, '<Error><Code>AccessDenied</Code></Error>'], ''), 'failed'],
      [
        'breaks after the store said that all is well',
        says([200, '  <Error><Code>InternalError</Code></Error>'], listed(16)),
        'failed',
      ],
      ['gets no word about a copy', says([200, ''], listed(16)), 'failed'],
      ['is not there afterwards', says([200, COPIED], listed()), 'failed'],
      ['is there under a longer name only', says([200, COPIED], listed(16, `${FILE}0`)), 'failed'],
      ['is there with another size', says([200, COPIED], listed(15)), 'changed'],
      [
        'can not be looked for afterwards',
        ({ method }) => (method === 'GET' ? [500, ''] : [200, COPIED]),
        'failed',
      ],
    ]),
  )('says so when the file %s', async (_, answers, expected) => {
    expect((await ask(COPY, await start(answers))).said).toBe(expected);
  });

  it('gives up in time when the store says nothing', async () => {
    const { said, complaint } = await ask(COPY, await start(() => undefined), {
      RECORD_SECONDS: '1',
    });
    expect(said).toBe('failed');
    expect(complaint).not.toBe('');
  });

  it('waits longer than for an upload, because a large file takes its time', async () => {
    const server = await start(() => undefined);
    store?.removeAllListeners('request');
    store?.on('request', (question, answer) => {
      setTimeout(
        () => {
          answer.end(question.method === 'GET' ? listed(16) : COPIED);
        },
        question.method === 'GET' ? 0 : 8_000,
      );
    });
    expect((await ask(COPY, server)).said).toBe('ok');
  }, 20_000);

  it('fails when nothing listens', async () => {
    expect((await ask(COPY)).said).toBe('failed');
  });
});

describe('the removal of a copy', () => {
  it('is only well when nothing is there, whether or not something was', async () => {
    expect((await ask(REMOVE, await start(says([204, ''], listed())))).said).toBe('ok');
    expect(questions.map(({ method, path }) => [method, path])).toEqual([
      ['DELETE', `/invented-records/${FILE}`],
      ['GET', '/invented-records/'],
      // Nobody may look there, so what it says to this is all that there is.
      ['DELETE', `/invented-locked/${FILE}`],
    ]);
    store?.close();
    expect((await ask(REMOVE, await start(says([204, ''], listed(16))))).said).toBe('failed');
    store?.close();
    const refused = says([403, '<Error><Code>AccessDenied</Code></Error>'], listed());
    expect(await ask(REMOVE, await start(refused))).toEqual({
      said: 'failed',
      complaint: 'Amazon S3 refused: 403 AccessDenied\n',
    });
  });
});

describe('a file that is blocked', () => {
  /** @param {string[]} [fails] questions that have no good answer @param {boolean} [isMoved] @returns {Answers} */
  const stores = (fails = [], isMoved = false) => {
    let isThere = !isMoved;
    let isFirstThere = true;
    return ({ method, path = '' }) => {
      if (fails.includes(`${method} ${path.split('/')[1]}`)) {
        return [500, ''];
      }
      if (method === 'PUT') {
        return [200, COPIED];
      }
      if (method === 'DELETE') {
        isThere &&= !path.startsWith('/invented-records/');
        isFirstThere &&= !path.startsWith('/invented-incoming/');
        return [204, ''];
      }
      const has = path.startsWith('/invented-records/') ? isThere : isFirstThere;
      return [200, has ? listed(16) : listed()];
    };
  };
  const asked = () => questions.map(({ method, path }) => `${method} ${path}`);

  it('is moved by the store itself, and gone from the two others afterwards', async () => {
    expect((await ask(LOCK, await start(stores()))).said).toBe('ok');
    expect(asked()).toEqual([
      'GET /invented-records/',
      `PUT /invented-locked/${FILE}`,
      `DELETE /invented-records/${FILE}`,
      'GET /invented-records/',
      `DELETE /invented-incoming/${FILE}`,
      'GET /invented-incoming/',
    ]);
    expect(questions[1]).toMatchObject({
      headers: {
        'x-amz-copy-source': `invented-records/${FILE}`,
        // Exactly the one that the list had.
        'x-amz-copy-source-if-match': '"another-tag"',
      },
    });
  });

  it('is only tidied up when it was moved before', async () => {
    expect((await ask(LOCK, await start(stores([], true)))).said).toBe('ok');
    expect(asked()).toEqual([
      'GET /invented-records/',
      `DELETE /invented-incoming/${FILE}`,
      'GET /invented-incoming/',
    ]);
  });

  it('stays where it is when it could not be moved', async () => {
    expect((await ask(LOCK, await start(stores(['PUT invented-locked'])))).said).toBe('failed');
    expect(asked()).toEqual(['GET /invented-records/', `PUT /invented-locked/${FILE}`]);
    store?.close();
    const breaks = says([200, '  <Error><Code>InternalError</Code></Error>'], listed(16));
    expect((await ask(LOCK, await start(breaks))).said).toBe('failed');
    expect(asked().filter((one) => one.startsWith('DELETE'))).toEqual([]);
  });

  it.each(['GET invented-records', 'DELETE invented-records', 'DELETE invented-incoming'])(
    'is not done when this fails: %s',
    async (question) => {
      expect((await ask(LOCK, await start(stores([question])))).said).toBe('failed');
    },
  );

  it('is deleted there also when the other store does not answer', async () => {
    expect((await ask(REMOVE, await start(stores(['DELETE invented-records'])))).said).toBe(
      'failed',
    );
    expect(asked()).toContain(`DELETE /invented-locked/${FILE}`);
    store?.close();
    expect((await ask(REMOVE, await start(stores(['DELETE invented-locked'])))).said).toBe(
      'failed',
    );
  });
});

describe('the store of the Records', () => {
  // It gives an object only to a signed address (records.yaml), and a look at one counts as that.
  it('is only ever asked for a list, never for a file or with a signed header', async () => {
    const asked = [];
    for (const [question, first, then] of /** @type {[string, [number, string], string][]} */ ([
      [COPY, [200, COPIED], listed(16)],
      [FIND, [500, ''], listed(16)],
      [FIND, [500, ''], listed()],
      [REMOVE, [204, ''], listed()],
    ])) {
      await ask(question, await start(says(first, then)));
      asked.push(...questions);
      store?.close();
    }
    expect(asked.map(({ method, path }) => `${method} ${path}`)).toEqual([
      `PUT /invented-records/${FILE}`,
      'GET /invented-records/',
      'GET /invented-records/',
      'GET /invented-records/',
      `DELETE /invented-records/${FILE}`,
      'GET /invented-records/',
      `DELETE /invented-locked/${FILE}`,
    ]);
    for (const { headers } of asked) {
      expect(headers).not.toHaveProperty('authorization');
    }
  });

  it.each([
    '',
    'copy',
    `copy ../${FILE} invented-tag 16`,
    `copy ${FILE} invented"tag 16`,
    `copy ${FILE} invented-tag 0`,
    `copy ${FILE} invented-tag -1`,
    `copy ${FILE} invented-tag 16 more`,
    `copy ${FILE.toUpperCase()} invented-tag 16`,
    `remove ${FILE} ${FILE}`,
    'remove',
    `read ${FILE}`,
    'lock',
    `lock ${FILE} ${FILE}`,
    `lock ../${FILE}`,
    'find',
    `find ${FILE} ${FILE}`,
    `find ../${FILE}`,
  ])('is never asked "%s"', async (question) => {
    const { said, complaint } = await ask(question, await start(() => [200, '']));
    expect(said).toBe('failed');
    expect(complaint).toBe('this is not a question\n');
    expect(questions).toEqual([]);
  });
});
