import { spawnSync } from 'node:child_process';
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import viteConfig from '../website/vite.config.ts';
import {
  checkAccepted,
  compareClaims,
  compareStories,
  fill,
  fingerprintOf,
  firstPageProblems,
  LEGAL_PAGES,
  PROMISE,
  problemsOf,
  readClaims,
  readFirstPages,
  readPages,
  WEBSITE,
  withParts,
  wordsOf,
} from './website.ts';

const claims = readClaims();
const page = (name: string) => readFileSync(join(WEBSITE, name), 'utf8');
const VALUES = {
  legalName: 'Blue Gum & Sons Pty Ltd',
  contact: 'hello@blue-gum.com.au',
  requestPeriod: '9 years',
  emailPeriod: '8 months',
};
const NOTHING = { legalName: '', contact: '', requestPeriod: '', emailPeriod: '' };
const ENVIRONMENT = {
  FILESACROSS_LEGAL_NAME: VALUES.legalName,
  FILESACROSS_CONTACT_EMAIL: VALUES.contact,
  FILESACROSS_REQUEST_PERIOD: VALUES.requestPeriod,
  FILESACROSS_EMAIL_PERIOD: VALUES.emailPeriod,
};

/** What no finished page may show. */
const UNFINISHED = /\{\{|\[(legal|contact|set) |draft|<!-- (part|draft)/i;

/** Files of these tests, so that nothing depends on the stories or on what the founder accepted. */
const folder = mkdtempSync(join(tmpdir(), 'filesacross-website-'));
afterAll(() => {
  rmSync(folder, { recursive: true, force: true });
});
function file(name: string, content: string) {
  writeFileSync(join(folder, name), content);
  return join(folder, name);
}
const statusFile = (name: string, statuses: Record<string, string>) =>
  file(name, JSON.stringify({ development_status: statuses }));

describe('the list of claims', () => {
  it('has every text of every page, and nothing else', () => {
    expect(readPages()).toEqual([
      'index.html',
      'not-found.html',
      'privacy.html',
      'received-a-request.html',
      'security.html',
      'terms.html',
    ]);
    expect(compareClaims(claims)).toEqual([]);
    expect(readFirstPages()).toEqual(['first/index.html', 'first/not-found.html']);
    expect(compareClaims(claims, true)).toEqual([]);
    expect(Object.keys(claims)).toEqual(['every page', ...readPages(), ...readFirstPages()]);
  });

  it('notices a new text and a changed one', () => {
    const shared = Object.entries(claims['every page'] ?? {}).filter(([words]) => words !== 'Home');
    const changed = { ...claims, 'every page': { ...Object.fromEntries(shared), Start: [] } };
    expect(compareClaims(changed)).toEqual([
      ...readPages().map((name) => `${name}: not in website/claims.json: "Home"`),
      'every page: only in website/claims.json: "Start"',
    ]);
  });

  it('has the texts of the first page too', () => {
    const others = { ...claims, 'first/index.html': {} };
    const problems = compareClaims(others, true);
    expect(problems).toContain('first/index.html: not in website/claims.json: "What it will do"');
    expect(compareClaims(others)).toEqual([]);
  });

  it('names stories, and promises only where the founder accepts the wording', () => {
    for (const [name, texts] of Object.entries(claims)) {
      for (const [words, needs] of Object.entries(texts)) {
        for (const need of needs) {
          // It ends 14 days after the first practice has started, so long after the publishing.
          expect(need, words).not.toBe('6-13');
          // Terms makes the same two promises.
          const isInTerms =
            name === 'index.html' && /pays us nothing|don't collect the fee/.test(words);
          const isPromise =
            need === PROMISE &&
            (LEGAL_PAGES.includes(name) || readFirstPages().includes(name) || isInTerms);
          expect(isPromise || /^[1-8]-\d+$/.test(need), `${words}: ${need}`).toBe(true);
        }
      }
    }
  });

  it('has no price and no word that promises too much', () => {
    const texts = Object.values(claims).flatMap((one) => Object.keys(one));
    // Prices, results nobody measured, and promises that nobody can keep.
    const never =
      /[$%]|\b(guarantee|certified|compliant|trusted by|independent|award|fully secure)/i;
    expect(texts.filter((words) => never.test(words))).toEqual([]);
  });
});

describe('the words of a page', () => {
  it('are all that can be read or heard, each sentence whole', () => {
    const html = `<title>T</title><meta name="description" content="D"><p>One <a href="/">two</a>.</p>
      <ul><li><strong>Three</strong> four</li></ul><ol><li><h3>Five</h3><p>Six</p></li></ol>
      <div>Loose</div><img alt="Seven"><p data-empty="Eight"></p><script>no</script><style>no</style>`;
    expect(wordsOf(html).sort()).toEqual(
      ['T', 'D', 'One two.', 'Three four', 'Five', 'Six', 'Loose', 'Seven', 'Eight'].sort(),
    );
  });
});

describe('publishing', () => {
  const stories = [...new Set(Object.values(claims).flatMap((one) => Object.values(one).flat()))];
  const done = Object.fromEntries(
    stories.filter((one) => one !== PROMISE).map((one) => [`${one}-invented-name`, 'done']),
  );

  it('waits for every story that a claim needs', () => {
    expect(compareStories(claims, done)).toEqual([]);
    expect(compareStories(claims, { ...done, '6-7-invented-name': 'review' })).toEqual([]);
    expect(compareStories(claims, { ...done, '4-3-invented-name': 'review' })).toEqual([
      expect.stringMatching(/^Story 4-3-invented-name is review, and \d+ of the texts need it$/),
    ]);
    const without = Object.fromEntries(
      Object.entries(done).filter(([story]) => story !== '1-8-invented-name'),
    );
    expect(compareStories(claims, { ...without, '1-80-other': 'done' })).toEqual([
      expect.stringMatching(/^Story 1-8 is unknown/),
    ]);
  });

  it('waits until Privacy and Terms are accepted as they are', () => {
    const accepted = Object.fromEntries(
      LEGAL_PAGES.map((name) => [name, fingerprintOf(page(name), name)]),
    );
    expect(checkAccepted(accepted)).toEqual([]);
    expect(checkAccepted({})).toHaveLength(2);
    const terms = page('terms.html');
    expect(fingerprintOf(terms.replaceAll('\n', '\n  '), 'terms.html')).toBe(
      accepted['terms.html'],
    );
    for (const [now, then] of [
      ['an archive', 'a library'],
      ['href="/privacy.html"', 'href="/other.html"'],
      ['<title>Terms', '<title>Rules'],
      ['<h2>What we can', '<h2 hidden>What we can'],
      [/on \d+ \w+ 20\d\d/, 'on 1 March 2030'],
      ['<!-- part:footer -->', ''],
    ] as const) {
      const other = terms.replace(now, then);
      expect(other).not.toBe(terms);
      const older = fingerprintOf(other, 'terms.html');
      expect(checkAccepted({ ...accepted, 'terms.html': older }), String(now)).toEqual([
        expect.stringMatching(/^terms\.html isn't accepted/),
      ]);
    }
  });

  it.each([
    ['', 'FILESACROSS_LEGAL_NAME'],
    ['  ', 'FILESACROSS_LEGAL_NAME'],
    ['[legal business name]', 'FILESACROSS_LEGAL_NAME'],
    ['Example Pty Ltd', 'FILESACROSS_LEGAL_NAME'],
  ])('refuses the name "%s"', (legalName, problem) => {
    const problems = problemsOf({ ...ENVIRONMENT, FILESACROSS_LEGAL_NAME: legalName });
    expect(problems.filter((one) => one.startsWith(problem))).toHaveLength(1);
    expect(problemsOf(ENVIRONMENT).filter((one) => one.startsWith(problem))).toEqual([]);
  });

  it.each(LEGAL_PAGES)('shows the date of the last change: %s', (name) => {
    expect(page(name)).toMatch(/<p>Last changed on \d{1,2} [A-Z][a-z]+ 20\d\d\.<\/p>/);
  });

  it.each(['FILESACROSS_REQUEST_PERIOD', 'FILESACROSS_EMAIL_PERIOD'])(
    'needs a period: %s',
    (name) => {
      const problemsWith = (period: string) =>
        problemsOf({ ...ENVIRONMENT, [name]: period }).filter((one) => one.startsWith(name));
      for (const period of [
        '',
        ' ',
        '7',
        'a while',
        '[set period]',
        '0 years',
        '1 years',
        '7 years!',
      ]) {
        expect(problemsWith(period), period).toHaveLength(1);
      }
      for (const period of ['1 year', '7 years', '18 months', '90 days']) {
        expect(problemsWith(period), period).toEqual([]);
      }
    },
  );

  it.each([
    '',
    'hello',
    'hello@clinic.example',
    'hello@example.com',
    'hello@example.com.au',
    'hello@mail.example.org',
    'hello@yourdomain.com.au',
    'a@b.com"><script>',
  ])('refuses the address "%s", also for the first page', (contact) => {
    const first = firstPageProblems({ ...ENVIRONMENT, FILESACROSS_CONTACT_EMAIL: contact });
    expect(first.filter((one) => one.startsWith('FILESACROSS_CONTACT'))).toHaveLength(1);
    const problems = problemsOf({ ...ENVIRONMENT, FILESACROSS_CONTACT_EMAIL: contact });
    expect(problems.filter((one) => one.startsWith('FILESACROSS_CONTACT'))).toHaveLength(1);
  });

  it('lets the first page out with only an address, until requests are sent', () => {
    const contact = { FILESACROSS_CONTACT_EMAIL: VALUES.contact };
    const problemsAt = (statuses: Record<string, string>) =>
      firstPageProblems({
        ...contact,
        FILESACROSS_SPRINT_STATUS: statusFile('3-3.yaml', statuses),
      });
    expect(problemsAt({ '3-3-send': 'backlog' })).toEqual([]);
    expect(problemsAt({ '3-3-send': 'done' })).toEqual([
      expect.stringMatching(/^Story 3-3-send is done/),
    ]);
    expect(problemsAt({ '3-30-other': 'backlog' })).toEqual(['Story 3-3 is unknown']);
  });

  it.each(['', '# nothing yet', 'development_status:', 'some words'])(
    'says that the status is missing when its file holds "%s"',
    (content) => {
      const environment = {
        ...ENVIRONMENT,
        FILESACROSS_SPRINT_STATUS: file('empty.yaml', content),
      };
      const reason = expect.stringMatching(/^The status of the stories is missing/) as string;
      expect(problemsOf(environment)).toContainEqual(reason);
      expect(firstPageProblems(environment)).toEqual([reason]);
    },
  );

  it('puts the name and address in, and takes the mark of a draft away', () => {
    for (const name of [...readPages(), 'first/index.html']) {
      const finished = fill(withParts(page(name), name), VALUES, true);
      expect(finished).toContain('href="mailto:hello@blue-gum.com.au"');
      expect(finished).not.toMatch(UNFINISHED);
    }
    expect(fill('{{legal name}}', VALUES, true)).toBe('Blue Gum &#38; Sons Pty Ltd');
    const legal = LEGAL_PAGES.map((name) => fill(page(name), NOTHING, false));
    legal.forEach((one) => {
      expect(one).toContain('This is a draft.');
    });
    expect(legal[0]).toContain('[set period]');
  });
});

/** The real commands, because they are what somebody uses before publishing. */
describe('the build for publishing', () => {
  const run = (script: string, settings: Record<string, string>, ...rest: string[]) =>
    spawnSync('npm', ['run', '--silent', script, '--', ...rest], {
      encoding: 'utf8',
      env: { PATH: process.env.PATH, HOME: folder, NO_COLOR: '1', ...settings },
    });
  const needed = [...new Set(Object.values(claims).flatMap((one) => Object.values(one).flat()))];
  const finished = Object.fromEntries(
    needed.filter((one) => one !== PROMISE).map((one) => [`${one}-invented`, 'done']),
  );
  let ready: Record<string, string>;
  beforeAll(() => {
    const accepted = LEGAL_PAGES.map((name) => [name, fingerprintOf(page(name), name)]);
    ready = {
      ...ENVIRONMENT,
      FILESACROSS_SPRINT_STATUS: statusFile('finished.yaml', finished),
      FILESACROSS_ACCEPTED: file('accepted.json', JSON.stringify(Object.fromEntries(accepted))),
    };
  });
  /** With what an earlier build left there. */
  const usedFolder = (name: string) => {
    const out = join(folder, name);
    mkdirSync(join(out, 'assets'), { recursive: true });
    writeFileSync(join(out, 'index.html'), 'old');
    writeFileSync(join(out, 'old.html'), 'old');
    writeFileSync(join(out, 'assets', 'old.js'), 'old');
    return out;
  };

  it('stops with every reason, and leaves nothing to upload', () => {
    const out = usedFolder('refused');
    const settings = {
      FILESACROSS_SPRINT_STATUS: statusFile('early.yaml', { '4-3-invented': 'backlog' }),
      FILESACROSS_ACCEPTED: file('nothing.json', '{}'),
    };
    const { status, stderr } = run('website', settings, '--outDir', out);
    expect(status).toBe(1);
    for (const reason of [
      'FILESACROSS_LEGAL_NAME is missing',
      'FILESACROSS_CONTACT_EMAIL is missing',
      'FILESACROSS_REQUEST_PERIOD is missing',
      'FILESACROSS_EMAIL_PERIOD is missing',
      "privacy.html isn't accepted",
      "terms.html isn't accepted",
      'Story 4-3-invented is backlog',
      'Story 1-8 is unknown',
    ]) {
      expect(stderr).toContain(reason);
    }
    expect(readdirSync(out)).toEqual([]);
    // Without the private folder nobody knows whether it is true.
    const missing = { ...ready, FILESACROSS_SPRINT_STATUS: join(folder, 'missing.yaml') };
    expect(run('website', missing, '--outDir', out).stderr).toContain(
      'The status of the stories is missing',
    );
  });

  it('makes the five pages when nothing is missing', () => {
    const out = usedFolder('five');
    const { status, stderr } = run('website', ready, '--outDir', out);
    // Whoever publishes sees that these aren't the usual files.
    expect(stderr).toContain(`FILESACROSS_ACCEPTED is ${ready.FILESACROSS_ACCEPTED ?? ''}`);
    expect(stderr).toContain('FILESACROSS_SPRINT_STATUS is ');
    expect(status, stderr).toBe(0);
    expect(readdirSync(out).sort()).toEqual(['assets', ...readPages()]);
    expect(existsSync(join(out, 'assets', 'old.js'))).toBe(false);
    for (const name of readPages()) {
      const html = readFileSync(join(out, name), 'utf8');
      expect(html).toContain('Blue Gum &#38; Sons Pty Ltd');
      expect(html).toContain('href="mailto:hello@blue-gum.com.au"');
      expect(html).not.toMatch(UNFINISHED);
      // Every page has one address, except the one for unknown addresses, which nobody should find.
      const own = name === 'index.html' ? '' : name;
      const mark =
        name === 'not-found.html'
          ? '<meta name="robots" content="noindex"'
          : `<link rel="canonical" href="https://filesacross.com/${own}"`;
      expect(html).toContain(mark);
    }
    const privacy = readFileSync(join(out, 'privacy.html'), 'utf8');
    expect(privacy).toMatch(/9 years after it ended[^]*8 months after our last answer/);
  });

  it('makes the first page as soon as there is an address', () => {
    const out = usedFolder('first');
    const settings = {
      FILESACROSS_SPRINT_STATUS: statusFile('now.yaml', { '3-3-invented': 'backlog' }),
    };
    const refused = run('website:first', settings, '--outDir', out);
    expect(refused.status).toBe(1);
    expect(refused.stderr).toContain('FILESACROSS_CONTACT_EMAIL is missing');
    expect(readdirSync(out)).toEqual([]);

    const contact = { FILESACROSS_CONTACT_EMAIL: VALUES.contact };
    const { status, stderr } = run('website:first', { ...settings, ...contact }, '--outDir', out);
    expect(status, stderr).toBe(0);
    const pages = readFirstPages().map((name) => basename(name));
    expect(readdirSync(out).sort()).toEqual(['assets', ...pages]);
    const html = readFileSync(join(out, 'index.html'), 'utf8');
    expect(html).toContain('href="mailto:hello@blue-gum.com.au"');
    expect(html).toContain("FilesAcross isn't open yet.");
    expect(html).toContain('<link rel="canonical" href="https://filesacross.com/"');
    // Nothing of the finished website, which isn't true yet.
    expect(html).not.toMatch(/<script|<a (?!href="mailto:)/);
    expect(html).not.toMatch(UNFINISHED);
    // It is shown at any address, so its own files are named from the top.
    const unknown = readFileSync(join(out, 'not-found.html'), 'utf8');
    expect(unknown).toMatch(/href="\/assets\/[^"]+\.css"/);
    expect(unknown).toContain('<meta name="robots" content="noindex"');

    const late = { ...ready, ...contact };
    expect(run('website:first', late, '--outDir', out).stderr).toContain(
      'Story 3-3-invented is done',
    );
    expect(readdirSync(out)).toEqual([]);
  });

  it('empties no folder that holds anything else', () => {
    const out = usedFolder('other');
    writeFileSync(join(out, 'notes.txt'), 'important');
    const { status, stderr } = run('website', ready, '--outDir', out);
    expect(status).toBe(1);
    expect(stderr).toContain('holds files that no build made, such as notes.txt');
    expect(readdirSync(out).sort()).toEqual(['assets', 'index.html', 'notes.txt', 'old.html']);
  });

  it.each([
    ['website', 'first'],
    ['website', 'publish-first'],
    ['website/first', 'publish'],
    ['website/first', 'production'],
  ])('refuses the folder %s with the mode %s', (root, mode) => {
    const { status, stderr } = spawnSync(
      process.execPath,
      [
        ...['node_modules/vite/bin/vite.js', 'build', root, '--config', 'website/vite.config.ts'],
        ...['--mode', mode, '--outDir', join(folder, 'mixed')],
      ],
      { encoding: 'utf8', env: { PATH: process.env.PATH, ...ready } },
    );
    expect(status).toBe(1);
    expect(stderr).toContain('This mode builds ');
  });

  it('writes to the folders that the guide names', () => {
    const guide = readFileSync('infra/README.md', 'utf8');
    for (const mode of ['publish', 'publish-first']) {
      const { build, publicDir } = viteConfig({ command: 'build', mode });
      expect(build?.outDir).toBe(join(WEBSITE, '../target/website', mode));
      expect(publicDir).toBe(false);
      expect(guide).toContain(`target/website/${mode}\n`);
    }
  });
});
