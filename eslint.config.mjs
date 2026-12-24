import js from '@eslint/js';
import hooks from 'eslint-plugin-react-hooks';
import { defineConfig, globalIgnores } from 'eslint/config';
import tseslint from 'typescript-eslint';
import screens from './scripts/eslint-screens.mjs';

/** Only api/ talks to the server, so that every call uses the generated types (Q-20). */
const CALLS = ['fetch', 'XMLHttpRequest', 'WebSocket', 'EventSource'];
const onlyApi = 'Only api/ calls the server.';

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
      '@typescript-eslint/no-unsafe-enum-comparison': 'off',
    },
  },
  {
    files: ['{staff,secure}-app/src/**/*.{ts,tsx}'],
    extends: [hooks.configs.flat['recommended-latest']],
    plugins: {
      screens: /** @type {import('eslint').ESLint.Plugin} */ (/** @type {unknown} */ (screens)),
    },
    rules: {
      'no-console': 'error',
      'screens/no-typed-words': 'error',
      'screens/no-typed-colours': 'error',
    },
  },
  {
    files: ['{staff,secure}-app/src/**/*.{ts,tsx}'],
    ignores: ['*/src/api/**', '**/*.test.{ts,tsx}'],
    rules: {
      'no-restricted-globals': ['error', ...CALLS.map((name) => ({ name, message: onlyApi }))],
      'no-restricted-properties': [
        'error',
        ...['window', 'globalThis', 'self'].flatMap((object) =>
          CALLS.map((property) => ({ object, property, message: onlyApi })),
        ),
        { object: 'navigator', property: 'sendBeacon', message: onlyApi },
      ],
    },
  },
);
