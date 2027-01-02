/**
 * The founder's side of the upload test. See README.md in this folder, which says first what it costs
 * and what can't be undone. Nothing here runs by itself.
 *
 *   node infra/upload-test/test.mjs publish        puts the page online
 *   node infra/upload-test/test.mjs prepare        makes a link for one visit, and says when it ends
 *   node infra/upload-test/test.mjs finish LINK    puts the files together, and waits for the scanner
 *   node infra/upload-test/test.mjs scans          sends one file of each kind to the scanner
 */
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { setTimeout as pause } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { arrived, ask, complete, Refusal, sizes, start, ticket, valueOf } from './s3.mjs';

/** The sizes of the two test files. */
export const SMALL = 10_000_000;
export const LARGE = 500_000_000;

/** At most. A link never works longer than the sign-in that made it. */
const VALID_HOURS = 12;

/** How long the scanner may take before this stops waiting. */
const PATIENCE = 60 * 60_000;

/** How often this asks for the scanner's answer. */
const EVERY = 5_000;

/** The same as in InventedFiles.java, which a test compares. */
export const KINDS = [
  'letter.pdf',
  'scan.pdf',
  'photo.png',
  'photo.jpg',
  'photo.tiff',
  'export.xml',
  'plain.zip',
  'nested.zip',
  'extreme.zip',
  'damaged.pdf',
  'damaged.zip',
  'protected.pdf',
  'protected.zip',
  'common-password.zip',
  'virus-test.txt',
  'virus-test.zip',
  'virus-test-protected.zip',
];

/**
 * @typedef {import('./s3.mjs').Store} Store
 * @typedef {{ uploads: Store, pages: Store, page: string, until: Date }} Place
 *   until: when the sign-in ends
 */

const ENDED =
  'The sign-in has ended. Do step 2 of infra/upload-test/README.md again, then repeat this command.';

/** @param {Place} place */
export async function publish({ pages }) {
  for (const [name, type] of [
    ['upload-test.css', 'text/css'],
    ['upload-test.mjs', 'text/javascript'],
    ['index.html', 'text/html; charset=utf-8'],
  ]) {
    const file = new URL(`page/${name}`, import.meta.url);
    await ask(pages, 'PUT', name ?? '', {
      body: new Uint8Array(readFileSync(file)),
      type: type ?? '',
    });
  }
}

/**
 * @param {Place} place
 * @param {{ small?: number, large?: number, part?: number }} [options]
 * @returns {Promise<{ link: string, until: Date }>} the link, and when it runs out
 */
export async function prepare(
  { uploads, pages, page, until: signedIn },
  { small = SMALL, large = LARGE, part } = {},
) {
  const id = randomBytes(16).toString('hex');
  // A minute less, because the signatures are made a moment later.
  const left = Math.floor((signedIn.getTime() - Date.now()) / 1_000) - 60;
  if (!(left > 0)) throw new Error(ENDED);
  const seconds = Math.min(VALID_HOURS * 3_600, left);
  const until = new Date(Date.now() + seconds * 1_000);
  const options = { seconds, ...(part === undefined ? {} : { part }) };
  const body = JSON.stringify({
    until: until.toISOString(),
    uploads: [
      await ticket(uploads, `${id}/small`, small, options),
      await ticket(uploads, `${id}/large`, large, options),
    ],
  });
  await ask(pages, 'PUT', `tickets/${id}.json`, { body, type: 'application/json' });
  return { link: `${page}/#${id}`, until };
}

/**
 * The scanner writes its answer beside the file. One question without an answer doesn't end the
 * waiting, but a refusal that would come again does.
 *
 * @param {Store} store
 * @param {string} name
 * @param {{ patience?: number, every?: number }} [options]
 */
export async function scanned(store, name, { patience = PATIENCE, every = EVERY } = {}) {
  const limit = Date.now() + patience;
  for (;;) {
    try {
      const tags = await ask(store, 'GET', name, { query: { tagging: '' } });
      const answer = tags.split('<Tag>').find((tag) => tag.includes('GuardDutyMalwareScanStatus'));
      if (answer !== undefined) return valueOf(answer, 'Value');
    } catch (problem) {
      if (problem instanceof Refusal && problem.status < 500 && problem.status !== 429) {
        throw problem;
      }
    }
    if (Date.now() + every > limit) return 'nothing yet, and this stopped waiting';
    await pause(every);
  }
}

/** @param {number} from */
const since = (from) => `${((Date.now() - from) / 1_000).toFixed(0)} s`;

/**
 * Puts a file together and waits for the scanner. The clock starts when S3 is asked to put it together.
 *
 * @param {Store} store
 * @param {string} name
 * @param {string} upload
 * @param {Awaited<ReturnType<typeof arrived>>} parts
 * @param {typeof scanned} scan
 */
async function completeAndScan(store, name, upload, parts, scan) {
  const began = Date.now();
  await complete(store, name, upload, parts);
  const together = since(began);
  const result = await scan(store, name);
  return `put together in ${together}. Scanner: ${result}, ${since(began)} after S3 was asked to put it together.`;
}

/**
 * @param {Place} place
 * @param {string} link
 * @param {{ scan?: typeof scanned, say?: (line: string) => void }} [options]
 */
export async function finish({ uploads, pages }, link, { scan = scanned, say = console.log } = {}) {
  const id = /#([0-9a-f]{32})$/.exec(link)?.[1];
  if (id === undefined) throw new Error('That is not the whole link.');
  /** @type {{ uploads: Awaited<ReturnType<typeof ticket>>[] }} */
  const { uploads: files } = JSON.parse(await ask(pages, 'GET', `tickets/${id}.json`));
  for (const { name, size, uploadId, parts: expected } of files) {
    const what = `${Math.round(size / 1_000_000)} MB`;
    const parts = await arrived(uploads, name, uploadId).catch((/** @type {unknown} */ problem) => {
      if (problem instanceof Refusal && problem.code === 'NoSuchUpload') return undefined;
      throw problem;
    });
    if (parts === undefined) {
      // Then nobody knows any more when the clock would have started.
      say(`${what}: was finished before. Scanner: ${await scan(uploads, name)}.`);
      continue;
    }
    if (parts.length < expected.length) {
      say(`${what}: only ${parts.length} of ${expected.length} parts arrived. Not finished.`);
      continue;
    }
    const times = parts.map(({ time }) => time.getTime());
    say(
      `${what}: arrived. First part ${new Date(Math.min(...times)).toISOString()}, last part ${new Date(Math.max(...times)).toISOString()}.`,
    );
    say(`${what}: ${await completeAndScan(uploads, name, uploadId, parts, scan)}`);
  }
}

/**
 * @param {Place} place
 * @param {(kind: string) => Uint8Array<ArrayBuffer>} make
 * @param {{ scan?: typeof scanned, say?: (line: string) => void }} [options]
 */
export async function scans({ uploads }, make, { scan = scanned, say = console.log } = {}) {
  const folder = randomBytes(8).toString('hex');
  for (const kind of KINDS) {
    const name = `${folder}/${kind}`;
    const content = make(kind);
    const upload = await start(uploads, name);
    let at = 0;
    for (const [index, length] of sizes(content.length).entries()) {
      await ask(uploads, 'PUT', name, {
        query: { partNumber: String(index + 1), uploadId: upload },
        body: content.subarray(at, at + length),
      });
      at += length;
    }
    const parts = await arrived(uploads, name, upload);
    say(`${kind}: ${await completeAndScan(uploads, name, upload, parts, scan)}`);
  }
}

/** Never on this computer's disk, where its own virus scanner would find the test text. @param {string} kind */
export function make(kind) {
  const classes = [
    'transfers/target/test-classes',
    'transfers/target/classes',
    readFileSync('transfers/target/invented-files.classpath', 'utf8'),
  ];
  const maker = 'com.filesacross.transfers.files.InventedFiles';
  // Without the sign-in, which only this program needs.
  const env = Object.fromEntries(
    Object.entries(process.env).filter(([name]) => !name.startsWith('AWS_')),
  );
  return new Uint8Array(
    execFileSync('java', ['-cp', classes.join(':'), maker, kind], {
      env,
      maxBuffer: 1 << 28,
      stdio: ['ignore', 'pipe', 'pipe'],
    }),
  );
}

/** @param {string} name */
function setting(name) {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is missing. See infra/upload-test/README.md.`);
  return value;
}

/** @returns {Place} */
function place() {
  const region = 'ap-southeast-2';
  const access = {
    key: setting('AWS_ACCESS_KEY_ID'),
    secret: setting('AWS_SECRET_ACCESS_KEY'),
    // Never a permanent key: that one has no token.
    token: setting('AWS_SESSION_TOKEN'),
  };
  const until = new Date(setting('AWS_CREDENTIAL_EXPIRATION'));
  if (!(until > new Date())) throw new Error(ENDED);
  /** @param {string} bucket */
  const store = (bucket) => ({
    address: `https://${bucket}.s3.${region}.amazonaws.com`,
    region,
    access,
  });
  return {
    uploads: store(setting('UPLOADS')),
    pages: store(setting('PAGES')),
    page: setting('PAGE').replace(/\/$/, ''),
    until,
  };
}

/** @param {string | undefined} command @param {string} link */
async function run(command, link) {
  if (command === 'publish') {
    await publish(place());
    console.log('The page is online.');
  } else if (command === 'prepare') {
    const { link: made, until } = await prepare(place());
    console.log(
      `${made}\nIt works until ${until.toLocaleString('en-AU', { timeZoneName: 'short' })}.`,
    );
  } else if (command === 'finish') {
    await finish(place(), link);
  } else if (command === 'scans') {
    await scans(place(), make);
  } else {
    throw new Error('publish, prepare, finish LINK or scans. See infra/upload-test/README.md.');
  }
}

/** What to tell the founder. @param {unknown} problem */
export function explain(problem) {
  if (problem instanceof Refusal && ['ExpiredToken', 'InvalidToken'].includes(problem.code)) {
    return ENDED;
  }
  return problem instanceof Error ? problem.message : String(problem);
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const [, , command, link = ''] = process.argv;
  await run(command, link).catch((/** @type {unknown} */ problem) => {
    console.error(explain(problem));
    process.exitCode = 1;
  });
}
