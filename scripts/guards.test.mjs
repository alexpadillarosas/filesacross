/** Proves that the code checks really fail when a rule is broken. */
import { ESLint } from 'eslint';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import stylelint from 'stylelint';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';

const eslint = new ESLint();

const RULES = [
  'screens/no-typed-words',
  'screens/no-typed-colours',
  'no-restricted-globals',
  'no-restricted-properties',
];

/**
 * @param {string} text
 * @param {string} path
 */
async function broken(text, path) {
  const [result] = await eslint.lintText(text, { filePath: path });
  expect(result?.fatalErrorCount).toBe(0);
  return result?.messages.map(({ ruleId }) => ruleId).filter((id) => RULES.includes(id ?? ''));
}

describe('words and colours in a screen', () => {
  // An existing file, because the type-aware rules only read files of the project.
  const filePath = 'secure-app/src/features/status/StatusPage.tsx';

  /** @param {string} part */
  async function restricted(part) {
    const found = await broken(
      `declare const t: (key: string) => string;\ndeclare const a: boolean;\nexport const X = () => ${part};\nexport { t, a };\n`,
      filePath,
    );
    return found?.length;
  }

  it.each([
    '<p>Hello</p>',
    '<>Hello</>',
    "<p>{'Hello'}</p>",
    '<p>{`Hello`}</p>',
    "<p>{a ? 'Yes' : t('no')}</p>",
    "<p>{a && 'Yes'}</p>",
    '<img alt="A boat" />',
    "<button aria-label={'Close'} />",
    "<button title={a ? 'Close' : t('open')} />",
    '<p className="text-[#ff0000]" />',
    "<p style={{ color: 'rgb(1 2 3)' }} />",
    "<p>{'Hello ' + t('name')}</p>",
    "<p>{t('name') + (a ? '' : ' (away)')}</p>",
    "<p>{['Hello', t('name')]}</p>",
    "<p>{['Hello', t('name')].join(' ')}</p>",
    "<p>{a ? (a ? t('x') : 'Deep') : t('y')}</p>",
    "<p>{a && (a ? t('x') : 'Deep')}</p>",
    "<img alt={'A ' + t('boat')} />",
    "<p style={{ color: 'red' }} />",
    "<p style={{ border: a ? '1px solid Navy' : '0' }} />",
    '<p className="text-[red]" />',
    '<p className="bg-white p-2" />',
    "<p className={a ? 'text-red-500' : 'text-ink'} />",
  ])('%s is refused', async (part) => {
    expect(await restricted(part)).toBe(1);
  });

  it.each([
    "<p>{t('hello')}</p>",
    "<p className={a ? 'bg-paper' : 'bg-sea'} aria-live=\"polite\">{t('hello')}: 1</p>",
    "<a href=\"#main\" title={t('hello')}>{t('hello')}</a>",
    '<a href="#add" />',
    "<a href={a ? '#fee' : '#decade'} />",
    "<p>{t('hello') + ': ' + t('name')}</p>",
    "<p>{String(a) === 'true' ? t('x') : t('y')}</p>",
    '<p className="whitespace-pre text-on bg-act" style={{ color: \'inherit\' }} />',
  ])('%s is accepted', async (part) => {
    expect(await restricted(part)).toBe(0);
  });
});

describe('calls to the server', () => {
  it.each([
    "void fetch('/api')",
    "void window.fetch('/api')",
    "void globalThis.fetch('/api')",
    "navigator.sendBeacon('/api')",
    'export const x = new XMLHttpRequest()',
  ])('%s is refused outside api/', async (statement) => {
    expect(await broken(statement, 'staff-app/src/features/sign-in/SignInForm.tsx')).toHaveLength(
      1,
    );
    expect(await broken(statement, 'staff-app/src/api/status.ts')).toEqual([]);
  });
});

describe('colours in CSS', () => {
  /**
   * @param {string} colour
   * @param {string} codeFilename
   */
  async function warnings(colour, codeFilename) {
    const { results } = await stylelint.lint({ code: `a { color: ${colour}; }`, codeFilename });
    return results[0]?.warnings.length;
  }

  it.each(['#fff', 'red', 'rgb(1 2 3)', 'light-dark(var(--a), var(--b))', 'oklch(0.7 0.1 200)'])(
    '%s is refused outside ui-tokens',
    async (colour) => {
      expect(await warnings(colour, 'staff-app/src/index.css')).toBe(1);
    },
  );

  it('are accepted by role, and by value in ui-tokens', async () => {
    expect(await warnings('var(--ink)', 'staff-app/src/index.css')).toBe(0);
    expect(await warnings('#ffffff', 'ui-tokens/src/tokens.css')).toBe(0);
  });
});

describe('module boundaries', () => {
  /** @type {string} */
  let folder;

  /** Each file imports one other, and breaks the rule named beside it, or none. */
  const cases = [
    ['staff-app/src/shared/a.ts', '../features/one/x', 'common-folders-know-no-feature'],
    ['staff-app/src/layout/a.ts', '../features/one/x', 'common-folders-know-no-feature'],
    ['staff-app/src/api/a.ts', '../features/one/x', 'common-folders-know-no-feature'],
    ['staff-app/src/features/two/a.ts', '../one/x', 'a-feature-knows-no-other-feature'],
    [
      'staff-app/src/features/one/b.ts',
      '../../../../secure-app/src/main',
      'an-app-knows-no-other-module',
    ],
    ['secure-app/src/features/one/a.ts', '../../../../server/x', 'an-app-knows-no-other-module'],
    ['website/src/a.ts', '../../staff-app/src/shared/ok', 'an-app-knows-no-other-module'],
    ['ui-tokens/src/a.ts', '../../staff-app/src/shared/ok', 'ui-tokens-knows-nothing'],
    [
      'staff-app/src/features/one/c.ts',
      '../../api/generated/staff',
      'only-api-uses-the-generated-types',
    ],
    ['staff-app/src/features/one/d.ts', './missing', 'everything-is-found'],
    ['staff-app/src/features/one/e.ts', './x', undefined],
    ['staff-app/src/features/one/f.ts', '../../shared/ok', undefined],
    ['staff-app/src/api/client.ts', './generated/staff', undefined],
    ['staff-app/src/features/one/g.ts', '../../../../ui-tokens/src/ok', undefined],
    ['staff-app/src/features/one/h.ts', 'openapi-fetch', 'only-api-calls-the-server'],
    ['staff-app/src/api/h.ts', 'openapi-fetch', undefined],
    ['secure-app/src/shared/p.ts', 'primereact', 'primereact-only-in-staff-app'],
    ['staff-app/src/shared/p.ts', 'primereact', undefined],
    ['staff-app/src/shared/t.ts', 'vitest', 'no-test-tools-in-the-app'],
    ['staff-app/src/shared/t.test.ts', 'vitest', undefined],
    ['staff-app/src/shared/round.ts', './round', 'no-circles'],
  ];

  beforeAll(() => {
    folder = mkdtempSync(join(tmpdir(), 'filesacross-modules-'));
    /**
     * @param {string} file
     * @param {string} text
     */
    const write = (file, text) => {
      mkdirSync(dirname(join(folder, file)), { recursive: true });
      writeFileSync(join(folder, file), text);
    };
    for (const target of [
      'staff-app/src/features/one/x.ts',
      'staff-app/src/shared/ok.ts',
      'staff-app/src/api/generated/staff.ts',
      'secure-app/src/main.ts',
      'server/x.ts',
      'ui-tokens/src/ok.ts',
    ]) {
      write(target, 'export const x = 1;\n');
    }
    // As in the real project: an app lists its own libraries, and the whole project the tools.
    const listed = { 'openapi-fetch': '1.0.0', primereact: '1.0.0' };
    write('package.json', JSON.stringify({ devDependencies: { vitest: '1.0.0' } }));
    for (const app of ['staff-app', 'secure-app']) {
      write(`${app}/package.json`, JSON.stringify({ dependencies: listed }));
    }
    for (const name of ['openapi-fetch', 'primereact', 'vitest']) {
      write(`node_modules/${name}/package.json`, JSON.stringify({ name, main: 'index.js' }));
      write(`node_modules/${name}/index.js`, 'exports.x = 1;\n');
    }
    copyFileSync('tsconfig.json', join(folder, 'tsconfig.json'));
    for (const [file = '', imported] of cases) {
      write(file, `import { x } from '${imported}';\nexport const y = x;\n`);
    }
  });

  afterAll(() => {
    rmSync(folder, { recursive: true, force: true });
  });

  // The command line, because that is what reads all of the real settings.
  it('are broken exactly where expected', () => {
    const { stdout, stderr } = spawnSync(
      process.execPath,
      [
        resolve('node_modules/dependency-cruiser/bin/dependency-cruiser.mjs'),
        ...['--config', resolve('.dependency-cruiser.mjs'), '--output-type', 'json'],
        ...['staff-app', 'secure-app', 'website', 'ui-tokens'],
      ],
      { cwd: folder, encoding: 'utf8' },
    );
    expect(stderr).toBe('');
    /** @type {import('dependency-cruiser').ICruiseResult} */
    const { summary } = JSON.parse(stdout);
    const found = summary.violations.map(({ from, rule }) => [from, rule.name]);

    expect(found.sort()).toEqual(
      cases
        .filter(([, , rule]) => rule !== undefined)
        .map(([file, , rule]) => [file, rule])
        .sort(),
    );
  });
});

describe('the search for known secrets in the logs of a test run', () => {
  /** @type {string} */
  let folder;
  beforeAll(() => {
    folder = mkdtempSync(join(tmpdir(), 'filesacross-logs-'));
    writeFileSync(join(folder, 'secrets'), 'robin@clinic.example\n123456\n-token_x\n');
    writeFileSync(join(folder, 'nothing'), '');
  });
  afterAll(() => {
    rmSync(folder, { recursive: true, force: true });
  });

  /**
   * @param {string} log
   * @param {string} [secrets]
   */
  function check(log, secrets = 'secrets') {
    writeFileSync(join(folder, 'log'), log);
    return spawnSync('scripts/check-logs.sh', [join(folder, secrets), join(folder, 'log')], {
      encoding: 'utf8',
    });
  }

  it.each(['mail to robin@clinic.example', 'code=123456', '"#-token_x"'])(
    'finds "%s", and does not repeat it',
    (line) => {
      const { status, stdout, stderr } = check(`fine\n${line}\n`);
      expect(status).toBe(1);
      expect(stderr).toContain('line 2');
      expect(stdout + stderr).not.toMatch(/robin|123456|token_x/);
    },
  );

  it('accepts a clean log, also with longer numbers', () => {
    expect(check('01:02:03.123456789 started\n').status).toBe(0);
  });

  it('refuses an empty log or list, which would prove nothing', () => {
    expect(check('').status).toBe(1);
    expect(check('started\n', 'nothing').status).toBe(1);
  });
});
