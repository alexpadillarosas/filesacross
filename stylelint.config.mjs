import { FUNCTIONS, HOLDS_COLOUR, PLAIN, STYLED } from './scripts/colours.mjs';

const message = 'Colour values belong in ui-tokens. Use a role, such as var(--ink).';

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
    'color-no-hex': true,
    // Tailwind's --theme() and --alpha() too, which make a colour of their own.
    'function-disallowed-list': [[...FUNCTIONS, 'theme', '--theme', '--alpha'], { message }],
    // Names of colours, also in a property such as --mine. The computer's own ones, such as Canvas,
    // only where a colour can stand, because some are ordinary words.
    'declaration-property-value-disallowed-list': [
      { '/./': [PLAIN], [`/${HOLDS_COLOUR.source}/i`]: [PLAIN, STYLED] },
      { message },
    ],
    // Takes classes with values in square brackets. The screens use classes directly.
    'at-rule-disallowed-list': [['apply'], { message }],
  },
  overrides: [
    {
      files: ['ui-tokens/src/**/*.css'],
      rules: { 'color-no-hex': null, 'function-disallowed-list': null },
    },
  ],
};
