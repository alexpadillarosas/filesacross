/** Proves that the code checks really fail when a rule is broken. */
import { cruise } from 'dependency-cruiser';
import { ESLint } from 'eslint';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import stylelint from 'stylelint';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import modules from '../.dependency-cruiser.mjs';

describe('words and colours in a screen', () => {
  // An existing file, because the type-aware rules only read files of the project.
  const filePath = 'secure-app/src/features/status/StatusPage.tsx';
  const eslint = new ESLint();

  /** @param {string} part */
  async function restricted(part) {
    const [result] = await eslint.lintText(
      `declare const t: (key: string) => string;\ndeclare const a: boolean;\nexport const X = () => ${part};\nexport { t, a };\n`,
      { filePath },
    );
    expect(result?.fatalErrorCount).toBe(0);
    return result?.messages.filter(({ ruleId }) => ruleId === 'no-restricted-syntax').length;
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
  ])('%s is refused', async (part) => {
    expect(await restricted(part)).toBe(1);
  });

  it.each([
    "<p>{t('hello')}</p>",
    "<p className={a ? 'bg-paper' : 'bg-sea'} aria-live=\"polite\">{t('hello')}: 1</p>",
    "<a href=\"#main\" title={t('hello')}>{t('hello')}</a>",
  ])('%s is accepted', async (part) => {
    expect(await restricted(part)).toBe(0);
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
    for (const [file = '', imported] of cases) {
      write(file, `import { x } from '${imported}';\nexport const y = x;\n`);
    }
  });

  afterAll(() => {
    rmSync(folder, { recursive: true, force: true });
  });

  it('are broken exactly where expected', async () => {
    const { output } = await cruise(['staff-app', 'secure-app', 'website', 'ui-tokens'], {
      baseDir: folder,
      validate: true,
      ruleSet: { forbidden: modules.forbidden ?? [] },
      tsPreCompilationDeps: true,
    });
    if (typeof output === 'string') {
      throw new Error(output);
    }
    const found = output.summary.violations.map(({ from, rule }) => [from, rule.name]);

    expect(found.sort()).toEqual(
      cases
        .filter(([, , rule]) => rule !== undefined)
        .map(([file, , rule]) => [file, rule])
        .sort(),
    );
  });
});
