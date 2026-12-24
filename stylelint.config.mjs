/** Colour values live only in ui-tokens. Everywhere else a colour is a role (AD-18). */
export default {
  ignoreFiles: [
    '**/node_modules/**',
    '**/dist/**',
    '**/target/**',
    '_bmad/**',
    '_bmad-output/**',
    '.agents/**',
    '.claude/**',
  ],
  rules: {
    'block-no-empty': true,
    'color-no-invalid-hex': true,
    'declaration-block-no-duplicate-properties': true,
    'no-duplicate-selectors': true,
    'property-no-unknown': true,
    'color-named': 'never',
    'color-no-hex': true,
    'function-disallowed-list': [
      [
        'rgb',
        'rgba',
        'hsl',
        'hsla',
        'hwb',
        'lab',
        'lch',
        'oklab',
        'oklch',
        'color',
        'color-mix',
        'light-dark',
      ],
      { message: 'Colour values belong in ui-tokens. Use a role, such as var(--ink).' },
    ],
  },
  overrides: [
    {
      files: ['ui-tokens/src/**/*.css'],
      rules: { 'color-no-hex': null, 'function-disallowed-list': null },
    },
  ],
};
