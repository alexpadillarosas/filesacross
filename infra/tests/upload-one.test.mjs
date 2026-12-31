/** The program that asks S3 about uploads. Its answers are tried with a real store in LocalUploadStoreTest. */
import { spawn, spawnSync } from 'node:child_process';
import { createServer } from 'node:http';
import { afterEach, describe, expect, it } from 'vitest';
import { sign } from '../upload-test/s3.mjs';

const PROGRAM = 'infra/server/bin/upload-one';
const FILE = '0190c1a0-0000-7000-8000-0000000000f1';
const SUM = 'ab'.repeat(32);
// Nothing listens there, so that a question that gets this far can't be answered.
const STORE = {
  INCOMING_ADDRESS: 'http://127.0.0.1:9/invented-incoming',
  INCOMING_KEY: 'INVENTEDKEY',
  INCOMING_SECRET: 'invented-secret',
  AWS_REGION: 'ap-southeast-2',
};

/** @param {string} input */
function answer(input) {
  const { stdout, stderr } = spawnSync(PROGRAM, {
    input,
    encoding: 'utf8',
    env: { PATH: process.env.PATH, ...STORE },
  });
  return { stdout, stderr };
}

/**
 * What its function "signed_address" makes.
 *
 * @param {unknown[]} given what it takes, with the time as text
 */
function signed(...given) {
  const call = `
import json, sys
from datetime import datetime
from importlib.machinery import SourceFileLoader
from types import ModuleType
sys.dont_write_bytecode = True
program = ModuleType("program")
SourceFileLoader("program", sys.argv[1]).exec_module(program)
*given, now = json.load(sys.stdin)
print(program.signed_address(*given, datetime.fromisoformat(now)), end="")`;
  const { stdout, stderr } = spawnSync('python3', ['-I', '-c', call, PROGRAM], {
    input: JSON.stringify(given),
    encoding: 'utf8',
  });
  expect(stderr).toBe('');
  return stdout;
}

describe('the signed addresses of uploads', () => {
  it('are what AWS shows in its own example', () => {
    const address = signed(
      'https://examplebucket.s3.amazonaws.com',
      'us-east-1',
      {
        // In pieces, because no file here may hold what looks like a key.
        key: ['AKIA', 'IOSFODNN7EXAMPLE'].join(''),
        secret: ['wJalrXUtnFEMI', 'K7MDENG', 'bPxRfiCYEXAMPLEKEY'].join('/'),
      },
      'GET',
      'test.txt',
      {},
      {},
      86_400,
      '2013-05-24T00:00:00+00:00',
    );
    expect(new URL(address).searchParams.get('X-Amz-Signature')).toBe(
      'aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404',
    );
  });

  it('are the same as those of the upload test, with a length and the token of a role', () => {
    const access = {
      key: 'INVENTEDKEY',
      secret: 'invented-secret',
      token: 'invented/token+with=signs',
    };
    const query = { partNumber: '2', uploadId: 'invented~upload/ID+1=' };
    for (const address of [
      'https://invented-store.s3.ap-southeast-2.amazonaws.com',
      'http://127.0.0.1:24329/invented-store',
    ]) {
      const theirs = sign({ address, region: 'ap-southeast-2', access }, 'PUT', FILE, {
        query,
        length: 5,
        seconds: 300,
        now: new Date('2026-12-25T20:49:33Z'),
      });
      const ours = signed(
        ...[address, 'ap-southeast-2', access, 'PUT', FILE, query, { 'content-length': '5' }, 300],
        '2026-12-25T20:49:33+00:00',
      );
      expect(new URL(ours).searchParams.get('X-Amz-Signature')).toBe(
        new URL(theirs).searchParams.get('X-Amz-Signature'),
      );
      expect(new URL(ours).pathname).toBe(new URL(theirs).pathname);
    }
  });

  it('are good for one part with one length and one content, for 5 minutes', () => {
    const { stdout, stderr } = answer(`sign ${FILE} invented 3 42 ${SUM}\n`);
    expect(stderr).toBe('');
    const [, address] = /^ok (\S+)\n$/.exec(stdout) ?? [];
    const { pathname, searchParams } = new URL(address ?? '');
    expect(pathname).toBe(`/invented-incoming/${FILE}`);
    expect(Object.fromEntries(searchParams)).toMatchObject({
      partNumber: '3',
      uploadId: 'invented',
      'X-Amz-Expires': '300',
      'X-Amz-SignedHeaders': 'content-length;host;x-amz-checksum-sha256',
    });
    // Another length, sum, part or upload needs another signature.
    const signatures = [
      `sign ${FILE} invented 3 42 ${SUM}`,
      `sign ${FILE} invented 3 43 ${SUM}`,
      `sign ${FILE} invented 3 42 ${'cd'.repeat(32)}`,
      `sign ${FILE} invented 4 42 ${SUM}`,
      `sign ${FILE} other 3 42 ${SUM}`,
      `sign ${FILE.replace('f1', 'f2')} invented 3 42 ${SUM}`,
    ].map((question) => /X-Amz-Signature=(\w+)/.exec(answer(`${question}\n`).stdout)?.[1]);
    expect(new Set(signatures)).toHaveProperty('size', signatures.length);
    expect(signatures).not.toContain(undefined);
  });
});

describe('the questions about uploads', () => {
  it.each([
    '',
    '\n',
    'read x\n',
    `read ${FILE}\n`,
    `find ${FILE}`,
    `find ../${FILE}\n`,
    `find ${FILE} --debug\n`,
    `find  ${FILE}\n`,
    `find ${FILE.toUpperCase()}\n`,
    `start ${FILE} invented\n`,
    `list ${FILE}\n`,
    `list ${FILE} invented&other=1\n`,
    `list ${FILE} ${'x'.repeat(3_000)}\n`,
    `sign ${FILE} invented 0 42 ${SUM}\n`,
    `sign ${FILE} invented 10001 42 ${SUM}\n`,
    `sign ${FILE} invented 1 0 ${SUM}\n`,
    `sign ${FILE} invented 1 ${16 * 1024 * 1024 + 1} ${SUM}\n`,
    `sign ${FILE} invented 1 42 ${SUM}0\n`,
    `sign ${FILE} invented 1 42 ${SUM} 86400\n`,
    `complete ${FILE} invented 1\n`,
    `complete ${FILE} invented 1\n1 tag\n`,
    `complete ${FILE} invented 1\n1 <Part> ${SUM}\n`,
    `complete ${FILE} invented 1001\n`,
    `cancel ${FILE} \n`,
    `cancel ${FILE} invented&other=1\n`,
    `cancel ${FILE} invented invented\n`,
  ])('are refused when they are something else: %j', (question) => {
    const { stdout, stderr } = answer(question);
    expect(stdout).toBe('failed\n');
    expect(stderr).toMatch(
      /^(this is not a (question|part|list of parts)|these are too many parts)\n$/,
    );
  });

  it('say nothing in the log about what was asked, also when the store is away', () => {
    for (const question of [
      ...[`start ${FILE}\n`, `find ${FILE}\n`, `cancel ${FILE}\n`],
      ...[`cancel ${FILE} invented-upload\n`, `list ${FILE} invented-upload\n`],
      `complete ${FILE} invented-upload 1\n1 invented-tag ${SUM}\n`,
    ]) {
      const { stdout, stderr } = answer(question);
      expect(stdout).toBe('failed\n');
      expect(stderr).toBe('an upload could not be handled: ConnectionRefusedError\n');
    }
  });
});

describe('the answers of the store', () => {
  const UPLOAD = 'invented-upload';
  /** @type {import('node:http').Server | undefined} */
  let server;
  afterEach(() => {
    server?.closeAllConnections();
    server?.close();
  });

  /**
   * The program, with a store that says what the test wants.
   *
   * @param {string} input
   * @param {(asked: string) => { status?: number, text?: string } | undefined} store what is asked
   *   for, as "GET <file or nothing> <query>". Nothing means that it never answers
   */
  async function ask(input, store) {
    /** @type {string[]} */
    const asked = [];
    const open = createServer((request, response) => {
      const { pathname, searchParams } = new URL(request.url ?? '', 'http://store.example');
      const query = [...searchParams]
        .filter(([name]) => !name.startsWith('X-Amz-'))
        .map(([name, value]) => (value ? `${name}=${value}` : name))
        .join('&');
      const what = `${request.method} ${pathname.replace(/^\/incoming\/?/, '')} ${query}`;
      asked.push(what);
      request.resume().on('end', () => {
        const answer = store(what);
        if (answer) {
          response.writeHead(answer.status ?? 200).end(answer.text ?? '');
        }
      });
    });
    server = open;
    await new Promise((next) => {
      open.listen(0, '127.0.0.1', () => {
        next(undefined);
      });
    });
    const address = open.address();
    const port = address && typeof address === 'object' ? address.port : 0;
    const program = spawn(PROGRAM, {
      env: {
        ...{ PATH: process.env.PATH, ...STORE },
        INCOMING_ADDRESS: `http://127.0.0.1:${port}/incoming`,
      },
    });
    let stdout = '';
    let stderr = '';
    program.stdout.on('data', (part) => {
      stdout += String(part);
    });
    program.stderr.on('data', (part) => {
      stderr += String(part);
    });
    program.stdin.write(input);
    await new Promise((next) => program.on('close', next));
    return { stdout, stderr, asked };
  }

  const NO_UPLOAD = { status: 404, text: '<Error><Code>NoSuchUpload</Code></Error>' };
  const NOTHING = { text: '<List></List>' };
  const LISTED = {
    text: `<List><Upload><Key>${FILE}</Key><UploadId>${UPLOAD}</UploadId></Upload></List>`,
  };
  const PART = {
    text: `<Parts><Part><PartNumber>1</PartNumber><Size>5</Size><ETag>"tag"</ETag><ChecksumSHA256>${Buffer.from(
      SUM,
      'hex',
    ).toString('base64')}</ChecksumSHA256></Part></Parts>`,
  };
  const UPLOADS = `GET  prefix=${FILE}&uploads`;
  const PARTS = `GET ${FILE} max-parts=1000&uploadId=${UPLOAD}`;
  const END = `DELETE ${FILE} uploadId=${UPLOAD}`;

  it('are read although spaces come first, as while S3 puts a file together', async () => {
    const { stdout, stderr, asked } = await ask(
      `complete ${FILE} ${UPLOAD} 1\n1 tag ${SUM}\n`,
      () => ({
        text: `${' '.repeat(40)}\n  <?xml version="1.0" encoding="UTF-8"?>\n<Result><ETag>"x"</ETag></Result>`,
      }),
    );
    expect(stderr).toBe('');
    expect(stdout).toBe('ok\n');
    expect(asked).toEqual([`POST ${FILE} uploadId=${UPLOAD}`]);
  });

  it('are not believed when S3 says after those spaces that it failed', async () => {
    const { stdout } = await ask(`complete ${FILE} ${UPLOAD} 1\n1 tag ${SUM}\n`, () => ({
      text: '   <?xml version="1.0"?><Error><Code>InternalError</Code></Error>',
    }));
    expect(stdout).toBe('failed\n');
  });

  it('count more than the wish to be done: what is left after cancelling is no "ok"', async () => {
    const { stdout, stderr } = await ask(`cancel ${FILE}\n`, (asked) =>
      asked === UPLOADS ? LISTED : NOTHING,
    );
    expect(stdout).toBe('failed\n');
    expect(stderr).toBe('something was left of an upload\n');
    // Or the file is there again.
    const again = await ask(`cancel ${FILE}\n`, (asked) =>
      asked.startsWith('GET  list-type=2')
        ? {
            text: `<List><Contents><Key>${FILE}</Key><Size>5</Size><ETag>"tag"</ETag></Contents></List>`,
          }
        : NOTHING,
    );
    expect(again).toMatchObject({ stdout: 'failed\n', stderr });
  });

  it('are asked about the upload that the server knows, although no list names it', async () => {
    let isThere = true;
    let isStubborn = true;
    const store = (/** @type {string} */ asked) => {
      if (asked === END) {
        isThere = isStubborn;
        return isStubborn ? {} : NO_UPLOAD;
      }
      return asked === PARTS ? (isThere ? PART : NO_UPLOAD) : NOTHING;
    };
    const first = await ask(`cancel ${FILE} ${UPLOAD}\n`, store);
    expect(first.asked.filter((asked) => asked === END)).toHaveLength(1);
    expect(first).toMatchObject({
      stdout: 'failed\n',
      stderr: 'something was left of an upload\n',
    });
    isStubborn = false;
    expect(await ask(`cancel ${FILE} ${UPLOAD}\n`, store)).toMatchObject({
      stdout: 'ok\n',
      stderr: '',
    });
    // Without its ID, nobody can find it.
    isThere = true;
    expect((await ask(`cancel ${FILE}\n`, store)).asked).not.toContain(END);
  });

  it('have a time limit, which says so', async () => {
    // Nobody ends the line.
    const silent = await ask('find ', () => undefined);
    expect(silent).toEqual({ stdout: 'failed\n', stderr: 'it took too long\n', asked: [] });
  }, 10_000);

  it.each([
    `list ${FILE} ${UPLOAD}\n`,
    `cancel ${FILE} ${UPLOAD}\n`,
    `complete ${FILE} ${UPLOAD} 1\n1 tag ${SUM}\n`,
    `start ${FILE}\n`,
  ])('bring nothing of the question into the log when they are a no: %j', async (question) => {
    for (const no of [
      { status: 403, text: `<Error><Code>AccessDenied</Code><Key>${FILE}</Key></Error>` },
      { status: 500, text: `${UPLOAD} ${FILE}` },
      { text: `${UPLOAD} is no XML` },
      {
        text: `<List><UploadId>${UPLOAD} &amp; ${FILE}</UploadId><IsTruncated>true</IsTruncated></List>`,
      },
    ]) {
      const { stdout, stderr } = await ask(question, () => no);
      if (stdout !== 'ok\n') {
        expect(stdout).toBe('failed\n');
        expect(stderr).toMatch(/^[\w ().:]+\n$/);
      }
      expect(stdout + stderr).not.toContain(UPLOAD);
      expect(stdout + stderr).not.toContain(FILE);
    }
  });

  it('have a time limit also for a store that says nothing', async () => {
    const { stdout, stderr } = await ask(`find ${FILE}\n`, () => undefined);
    expect(stdout).toBe('failed\n');
    expect(stderr).toBe('an upload could not be handled: TimeoutError\n');
  }, 15_000);

  it('refuse to sign what no part can be, and name nothing of it', () => {
    const { stdout, stderr } = answer(`sign ${FILE} ${UPLOAD} 10001 42 ${SUM}\n`);
    expect(stdout).toBe('failed\n');
    expect(stderr).toBe('this is not a part\n');
  });
});
