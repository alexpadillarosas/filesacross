import js from '@eslint/js';
import hooks from 'eslint-plugin-react-hooks';
import { defineConfig, globalIgnores } from 'eslint/config';
import tseslint from 'typescript-eslint';

const LETTER = '/\\p{L}/u';
const SPOKEN =
  '/^(alt|title|label|placeholder|header|summary|message|detail|aria-(label|description|placeholder|roledescription|valuetext|braillelabel))$/';
const TYPED = [
  `Literal[value=${LETTER}]`,
  `TemplateLiteral > TemplateElement[value.raw=${LETTER}]`,
];
/** Directly in braces, or as one of the choices there. Not the key in t('...'). */
const IN_BRACES = ['', '> ConditionalExpression ', '> LogicalExpression '];

const typedWords = [
  `JSXText[value=${LETTER}]`,
  `JSXAttribute[name.name=${SPOKEN}] > Literal[value=${LETTER}]`,
  ...IN_BRACES.flatMap((inside) =>
    TYPED.flatMap((typed) => [
      `:matches(JSXElement, JSXFragment) > JSXExpressionContainer ${inside}> ${typed}`,
      `JSXAttribute[name.name=${SPOKEN}] > JSXExpressionContainer ${inside}> ${typed}`,
    ]),
  ),
  `AssignmentExpression[left.object.name="document"][left.property.name="title"] > Literal[value=${LETTER}]`,
].map((selector) => ({
  selector,
  message: 'Words on a screen belong in the language file (Q-25).',
}));

const COLOUR =
  '/#([\\da-f]{3,4}|[\\da-f]{6}|[\\da-f]{8})\\b|\\b(rgb|hsl)a?\\(|\\b(hwb|lab|lch|oklab|oklch|color|color-mix|light-dark)\\(/i';
const typedColours = [`Literal[value=${COLOUR}]`, `TemplateElement[value.raw=${COLOUR}]`].map(
  (selector) => ({ selector, message: 'Colour values belong in ui-tokens. Use a role (AD-18).' }),
);

export default defineConfig(
  globalIgnores([
    '_bmad/',
    '_bmad-output/',
    '.agents/',
    '.claude/',
    'docs/',
    'skills/',
    '**/dist/',
    '**/target/',
    '**/api/generated/',
    'playwright-report/',
    'test-results/',
  ]),
  js.configs.recommended,
  tseslint.configs.strictTypeChecked,
  tseslint.configs.stylisticTypeChecked,
  {
    languageOptions: { parserOptions: { projectService: true } },
    linterOptions: { reportUnusedDisableDirectives: 'error' },
    rules: {
      // TypeScript already reports unknown names.
      'no-undef': 'off',
      '@typescript-eslint/restrict-template-expressions': ['error', { allowNumber: true }],
    },
  },
  {
    // These rules don't understand the type notes in plain JavaScript. TypeScript still checks them.
    files: ['scripts/**/*.mjs'],
    rules: {
      '@typescript-eslint/no-unsafe-assignment': 'off',
      '@typescript-eslint/no-unsafe-argument': 'off',
    },
  },
  {
    files: ['{staff,secure}-app/src/**/*.{ts,tsx}'],
    extends: [hooks.configs.flat['recommended-latest']],
    rules: {
      'no-console': 'error',
      'no-restricted-syntax': ['error', ...typedWords, ...typedColours],
    },
  },
);
