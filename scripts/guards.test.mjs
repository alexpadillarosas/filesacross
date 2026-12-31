/** Proves that the code checks really fail when a rule is broken. */
import { ESLint } from 'eslint';
import { spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import stylelint from 'stylelint';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { coloursInJava, coloursInPage, coloursInSettings } from './check-colours.mjs';
import { missingScreens, titlesIn } from './check-screens.mjs';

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
  const filePath = 'secure-app/src/features/status/SystemStatus.tsx';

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
    // SVG
    '<path fill="#fff" />',
    '<path fill="red" />',
    "<path stroke={a ? 'navy' : 'currentColor'} />",
    '<stop stopColor="white" />',
    '<rect fill="ButtonFace" />',
    // Style attributes
    "<p style={{ background: 'Canvas' }} />",
    "<p style={{ '--mine': 'tomato' }} />",
    // Tailwind
    '<p className="hover:bg-black/50" />',
    '<p className="[color:red]" />',
    '<p className="text-[color:red]" />',
    '<p className="shadow-[0_0_4px_red]" />',
    '<p className="bg-[rgb(1,2,3)]" />',
    '<p className="bg-[color-mix(in_srgb,var(--ink),var(--sea))]" />',
    '<p className="shadow-[0_0_4px_rgb(1,2,3)]" />',
    '<p className="bg-[Canvas]" />',
    '<p className="text-[color:Highlight]" />',
    '<p className="[background:Window]" />',
    '<meta name="theme-color" content="#5b3cc4" />',
    '<meta name="theme-color" content="rebeccapurple" />',
    '<animate attributeName="fill" from="red" />',
    '<animate attributeName="fill" to="#fee" />',
    '<animate attributeName="fill" by="navy" />',
    '<animate attributeName="fill" values="Canvas;currentColor" />',
    '<set attributeName="fill" to="tan" />',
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
    '<path fill="none" stroke="currentColor" d="M0 0" mask="url(#boat)" />',
    '<p className="bg-[var(--sea)] border-transparent accent-act" />',
    '<meta name="description" content="white" />',
    '<a href="#fee" title={undefined} />',
    "<p style={{ transition: 'background 0.2s', willChange: 'background', gridArea: 'menu' }} />",
    "<p style={{ background: 'var(--sea)', borderColor: 'var(--mark)' }} />",
    '<p className="transition-[background] [grid-area:menu] bg-[var(--field)]" />',
    "<p className={String(a) === 'red' ? 'bg-sea' : 'bg-paper'} />",
    '<p className="whitespace-pre text-on bg-act" style={{ color: \'inherit\' }} />',
  ])('%s is accepted', async (part) => {
    expect(await restricted(part)).toBe(0);
  });
});

describe('colours outside the elements of a screen', () => {
  it.each([
    "export const BUTTON = 'p-2 bg-red-500';",
    "export const BUTTON = 'p-2 text-[red]';",
    "export const LINE = { borderColor: 'red' };",
    "export const GREY = '#ccc';",
    "export const ink = 'red';",
    "export const ink = document.hidden ? 'inherit' : 'Navy';",
    "export const INKS = ['inherit', 'tan'];",
    "export const paint = (ink = 'red') => ink;",
    "export const paint = ({ ink = 'red' }) => ink;",
    "export let ink = ''; ink = 'red';",
    "export const LINK = { to: '#fee' };",
    "export const LINK = { href: '#fee' };",
    "document.body.setAttribute('style', 'color: red');",
    "document.body.style.cssText = 'color: red';",
    "document.body.style.color = 'red';",
    "document.body.style.setProperty('color', 'red');",
    "document.body.setAttribute('bgcolor', 'red');",
    'document.body.innerHTML = \'<p style="color:#f00">\';',
  ])('%s is refused', async (statement) => {
    for (const file of [
      'staff-app/src/shared/Field.tsx',
      'staff-app/src/firstPaint.js',
      'secure-app/src/main.tsx',
    ]) {
      expect(await broken(statement, file), file).toEqual(['screens/no-typed-colours']);
    }
  });

  it.each([
    "export const NAMES = { colour: 'Red Gum Clinic', field: 'mark' };",
    "export const kind = 'mark';",
    "export const kind = 'Red Gum Clinic';",
    "export const isRed = document.title === 'red';",
    "export const found = document.querySelector('tan');",
    "document.body.style.cssText = 'transition: background 0.2s';",
    "document.body.style.color = 'inherit';",
    "document.body.setAttribute('data-kind', 'red');",
  ])('%s is accepted', async (statement) => {
    expect(await broken(statement, 'staff-app/src/shared/Field.tsx')).toEqual([]);
  });
});

describe('colours in pages and pictures', () => {
  it.each([
    '<p style="color: #fff">',
    '<p style="color: rgb(1 2 3)">',
    '<p style="color: red">',
    '<body bgcolor="navy">',
    '<p class="bg-white">',
    '<p class="text-[#fff]">',
    '<p class="hover:text-red-500">',
    '<meta name="theme-color" content="#5b3cc4">',
    '<meta name="theme-color" content="rebeccapurple">',
    '<svg><path fill="#fff"/></svg>',
    '<svg><path fill="red"/></svg>',
    '<svg><stop stop-color="hsl(1 2% 3%)"/></svg>',
    '<svg><animate attributeName="fill" values="red;blue"/></svg>',
    '<style>p { color: red; }</style>',
    '<style>p{color:#fff}</style>',
    '<style>p { margin: 0; color: red }</style>',
    '<style>p { background: Canvas; }</style>',
    '<p style="margin: 0; background: linear-gradient(var(--sea), Window)">',
    '<p class="shadow-[0_0_4px_rgb(1,2,3)]">',
    '<p class="bg-[Canvas]">',
    '<p class="text-[color:Highlight]">',
    '<template><p style="color: red"></p></template>',
  ])('%s is refused', (text) => {
    expect(coloursInPage(text)).toHaveLength(1);
  });

  it.each([
    '<p style="color: inherit" class="bg-paper text-ink">Red and white</p>',
    '<a href="#fee" id="red">',
    '<meta name="description" content="White paper boats">',
    '<svg><path fill="currentColor" d="M0 0"/></svg>',
    '<svg><path mask="url(#fee)"/></svg>',
    '<p style="background: var(--sea)">',
    '<p style="transition: background 0.2s; will-change: background; grid-area: menu">',
    '<style>p { transition: background 0.2s; will-change: background; grid-area: menu; }</style>',
    '<style>a:hover .menu { background: var(--field); } /* color: red; */</style>',
    '<p>A&#160;boat</p>',
  ])('%s is accepted', (text) => {
    expect(coloursInPage(text)).toEqual([]);
  });

  const block = (/** @type {string} */ text) => `var page = """\n${text}\n""";`;
  it.each([
    'var page = "<p style=\\"color: red\\">";',
    'var page = "<p style=\'color: red\'>";',
    'var page = "<p style=\'color:" + " red\'>";',
    block('<svg><path fill="red"/></svg>'),
    block('#boat { margin: 0; }\n* { color: red }'),
    block('# a line with #5b3cc4'),
    block('* a line with #5b3cc4'),
    'String ink = "#5b3cc4";',
    'var css = "p { color: red; }";',
    'var css = "color: red";',
    'var css = "margin: 0; background: Canvas";',
    'var json = "{\\"theme_color\\": \\"red\\"}";',
    '// It\'s "one"\nvar css = "color: red"; // "',
  ])('%s is refused in Java', (code) => {
    expect(coloursInJava(code).length).toBeGreaterThan(0);
  });

  it.each([
    '/** Such as "#5b3cc4", or color: red. */',
    '// "color: red"',
    'var text = "A&#160;boat with a white sail: red ones are sold out";',
    'var css = "transition: background 0.2s; grid-area: menu; background: var(--sea)";',
    'List<String> red = white < 3 ? blue : List.of("red");',
  ])('%s is accepted in Java', (code) => {
    expect(coloursInJava(code)).toEqual([]);
  });

  it('are found in settings, and not in their comments', () => {
    expect(coloursInSettings('page.text=<b class="text-red-500">Hello</b>')).not.toEqual([]);
    expect(coloursInSettings('page.color=red')).not.toEqual([]);
    expect(coloursInSettings('# such as #5b3cc4\npage.text=Red Gum Clinic')).toEqual([]);
  });

  it('are looked for in every folder, also in files that are not committed yet', () => {
    const project = mkdtempSync(join(tmpdir(), 'filesacross-colours-'));
    try {
      const picture = '<svg><path fill="red"/></svg>';
      const resources = 'src/main/resources';
      /** One of each kind in each place, so that none can be left out by mistake. */
      const planted = Object.entries({
        'core/src/main/java/Page.java': 'class Page { String css = "p { color: red; }"; }',
        [`core/${resources}/en-AU.properties`]: 'page.text=<p style="color: red">Hello</p>',
        'secure-app/index.html': picture,
        'secure-app/public/app.webmanifest': '{ "theme_color": "red" }',
        'secure-app/src/boat.svg': picture,
        'server/src/main/java/Page.java': 'class Page { String css = "color: red"; }',
        [`server/${resources}/application.properties`]: 'page.color=#5b3cc4',
        [`server/${resources}/page.css`]: 'p { margin: 0; color: red }',
        [`server/${resources}/page.html`]: picture,
        [`server/${resources}/page.js`]: "document.body.style.color = 'red';",
        [`server/${resources}/page.json`]: '{ "color": "red" }',
        [`server/${resources}/page.txt`]: picture,
        [`server/${resources}/page.webmanifest`]: '{ "background_color": "red" }',
        [`server/${resources}/page.yaml`]: 'page:\n  color: red',
        'staff-app/index.html': picture,
        'staff-app/src/features/boat.svg': picture,
        'transfers/src/main/java/Page.java': 'class Page { String ink = "#5b3cc4"; }',
        [`transfers/${resources}/en-AU.properties`]: 'page.color=red',
        'website/index.html': picture,
      }).sort(([one], [other]) => (one < other ? -1 : 1));
      const allowed = Object.entries({
        // The place for values, a build that Git ignores, and tests.
        'ui-tokens/src/boat.svg': picture,
        'staff-app/dist/index.html': picture,
        'server/src/test/java/PageTest.java': 'class PageTest { String ink = "#5b3cc4"; }',
        // What is no colour.
        [`server/${resources}/fine.css`]: 'p { transition: background 0.2s; grid-area: menu; }',
        [`server/${resources}/fine.json`]: '{ "name": "Red Gum Clinic", "kind": "white" }',
        [`server/${resources}/fine.yaml`]: '# such as #5b3cc4\nkind: red',
      });
      for (const [file, text] of [...planted, ...allowed]) {
        mkdirSync(dirname(join(project, file)), { recursive: true });
        writeFileSync(join(project, file), text);
      }
      writeFileSync(join(project, '.gitignore'), 'dist/\n');
      spawnSync('git', ['init', '--quiet'], { cwd: project });
      const { status, stderr } = spawnSync(
        process.execPath,
        [resolve('scripts/check-colours.mjs')],
        { cwd: project, encoding: 'utf8' },
      );

      expect(status).toBe(1);
      const found = stderr.split('\n').slice(1, -1);
      expect([...new Set(found.map((line) => line.split(':')[0]))].sort()).toEqual(
        planted.map(([file]) => file),
      );
    } finally {
      rmSync(project, { recursive: true, force: true });
    }
  });
});

describe('the titles of the screens', () => {
  it('are missed in the browser and the mode that never opened them', () => {
    const folder = mkdtempSync(join(tmpdir(), 'filesacross-screens-'));
    try {
      const titles = titlesIn({
        pageTitle: '{{page}}',
        home: { title: 'Home', empty: 'Nothing here' },
        team: { removeTitle: 'Remove?' },
        setUp: { maybeDone: 'Ready?' },
      });
      expect(titles.map(([key]) => key)).toEqual([
        'home.title',
        'team.removeTitle',
        'setUp.maybeDone',
      ]);
      for (const browser of ['chromium', 'firefox', 'webkit']) {
        for (const mode of ['light', 'dark']) {
          const seen =
            browser === 'webkit' && mode === 'dark' ? 'Home\nReady?\n' : 'Home\nReady?\nRemove?\n';
          writeFileSync(join(folder, `${browser} ${mode}.txt`), seen);
        }
      }
      expect(missingScreens(folder, titles)).toEqual([
        'webkit, dark: no check with axe opened "Remove?" (team.removeTitle)',
      ]);
      rmSync(join(folder, 'firefox light.txt'));
      expect(missingScreens(folder, titles)).toHaveLength(4);
    } finally {
      rmSync(folder, { recursive: true, force: true });
    }
  });

  it('can hold names', () => {
    const folder = mkdtempSync(join(tmpdir(), 'filesacross-screens-'));
    /**
     * @param {string} heading
     * @param {string} [title]
     */
    const missingWith = (heading, title = '{{name}} is asking') => {
      const titles = titlesIn({ ask: { title } });
      for (const browser of ['chromium', 'firefox', 'webkit']) {
        for (const mode of ['light', 'dark']) {
          writeFileSync(join(folder, `${browser} ${mode}.txt`), `${heading}\n`);
        }
      }
      return missingScreens(folder, titles).length;
    };
    try {
      expect(missingWith('Harbour Clinic is asking')).toBe(0);
      expect(missingWith(' is asking')).toBe(6);
      expect(missingWith('Harbour Clinic is asking again')).toBe(6);
      const two = 'Tell {{name}} about {{patient}}?';
      expect(missingWith('Tell Harbour Clinic about Zo?', two)).toBe(0);
      expect(missingWith('Tell Harbour Clinic about ?', two)).toBe(6);
      expect(missingWith('Tell Harbour Clinic?', two)).toBe(6);
    } finally {
      rmSync(folder, { recursive: true, force: true });
    }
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

  it.each([
    'a { color: Canvas; }',
    'a { color: ButtonFace; }',
    'a { --mine: red; }',
    'a { --mine: #fff; }',
    'a { color: --alpha(var(--ink) / 50%); }',
    'a { color: theme(colors.red.500); }',
    'a { background: linear-gradient(red, var(--ink)); }',
    'a { @apply bg-[red]; }',
  ])('%s is refused', async (code) => {
    const { results } = await stylelint.lint({ code, codeFilename: 'secure-app/src/index.css' });
    expect(results[0]?.warnings.length).toBeGreaterThan(0);
  });

  it.each([
    'a { transition: background 0.2s; }',
    'a { will-change: background; }',
    'a { grid-area: menu; }',
    'a { background: var(--field); }',
  ])('%s is accepted', async (code) => {
    const { results } = await stylelint.lint({ code, codeFilename: 'secure-app/src/index.css' });
    expect(results[0]?.warnings).toEqual([]);
  });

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
    expect(check('_123456 1234567 x123456 robin@clinic.examples 12345').status).toBe(0);
  });

  it('refuses an empty log or list, which would prove nothing', () => {
    expect(check('').status).toBe(1);
    expect(check('started\n', 'nothing').status).toBe(1);
  });
});

describe('the search in the traces of browser tests', () => {
  const folder = mkdtempSync(join(tmpdir(), 'filesacross-traces-'));
  afterAll(() => {
    rmSync(folder, { recursive: true, force: true });
  });

  it('deletes only those with a signed address, and says which', () => {
    for (const [name, content] of Object.entries({
      good: 'GET /api/visitor/status',
      bad: 'PUT https://store.example/x?X-Amz-Expires=300&X-Amz-Signature=invented',
    })) {
      mkdirSync(join(folder, name));
      writeFileSync(join(folder, name, 'trace.network'), `fine\n${content}\n`);
      spawnSync('zip', ['-q', 'trace.zip', 'trace.network'], { cwd: join(folder, name) });
    }
    const search = () => spawnSync('scripts/check-traces.sh', [folder], { encoding: 'utf8' });
    const { status, stderr } = search();
    expect(status).toBe(1);
    expect(stderr).toContain('bad/trace.zip');
    expect(stderr).not.toMatch(/good|invented$/);
    expect(existsSync(join(folder, 'bad/trace.zip'))).toBe(false);
    expect(existsSync(join(folder, 'good/trace.zip'))).toBe(true);
    expect(search().status).toBe(0);
  });
});
