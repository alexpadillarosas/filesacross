/** Two ESLint rules for the screens of the apps. scripts/guards.test.mjs tests them. */

const LETTER = /\p{L}/u;

/** Attributes that a person sees or hears. */
const SPOKEN =
  /^(alt|title|label|placeholder|header|summary|message|detail|aria-(label|description|placeholder|roledescription|valuetext|braillelabel))$/;

const NAMES = `
  aliceblue antiquewhite aqua aquamarine azure beige bisque black blanchedalmond blue blueviolet
  brown burlywood cadetblue chartreuse chocolate coral cornflowerblue cornsilk crimson cyan
  darkblue darkcyan darkgoldenrod darkgray darkgreen darkgrey darkkhaki darkmagenta
  darkolivegreen darkorange darkorchid darkred darksalmon darkseagreen darkslateblue
  darkslategray darkslategrey darkturquoise darkviolet deeppink deepskyblue dimgray dimgrey
  dodgerblue firebrick floralwhite forestgreen fuchsia gainsboro ghostwhite gold goldenrod gray
  green greenyellow grey honeydew hotpink indianred indigo ivory khaki lavender lavenderblush
  lawngreen lemonchiffon lightblue lightcoral lightcyan lightgoldenrodyellow lightgray
  lightgreen lightgrey lightpink lightsalmon lightseagreen lightskyblue lightslategray
  lightslategrey lightsteelblue lightyellow lime limegreen linen magenta maroon mediumaquamarine
  mediumblue mediumorchid mediumpurple mediumseagreen mediumslateblue mediumspringgreen
  mediumturquoise mediumvioletred midnightblue mintcream mistyrose moccasin navajowhite navy
  oldlace olive olivedrab orange orangered orchid palegoldenrod palegreen paleturquoise
  palevioletred papayawhip peachpuff peru pink plum powderblue purple rebeccapurple red
  rosybrown royalblue saddlebrown salmon sandybrown seagreen seashell sienna silver skyblue
  slateblue slategray slategrey snow springgreen steelblue tan teal thistle tomato turquoise
  violet wheat white whitesmoke yellow yellowgreen
`
  .trim()
  .split(/\s+/)
  .join('|');

const VALUE =
  /#([\da-f]{3,4}|[\da-f]{6}|[\da-f]{8})\b|\b(rgb|hsl)a?\(|\b(hwb|lab|lch|oklab|oklch|color|color-mix|light-dark)\(/i;
/** A name in the square brackets of Tailwind, such as text-[red]. Clear enough anywhere. */
const BRACKETED = new RegExp(`-\\[(${NAMES})\\]`, 'i');
/** A name as a word of its own, or as a part between hyphens, such as bg-white. */
const NAMED = new RegExp(`(?<![\\w])(${NAMES})(?![\\w])`, 'i');

/**
 * @typedef {import('@typescript-eslint/utils').TSESTree.Node} Node
 * @typedef {import('@typescript-eslint/utils').TSESLint.RuleModule<'typed'>} Rule
 */

/**
 * The typed texts that an expression can give, however deep in choices, sums and lists. What goes
 * into a function, such as the key in t('...'), is not a text on the screen.
 *
 * @param {Node | null | undefined} node
 * @returns {Node[]}
 */
function textsOf(node) {
  switch (node?.type) {
    case 'Literal':
      return typeof node.value === 'string' && LETTER.test(node.value) ? [node] : [];
    case 'TemplateLiteral':
      return [
        ...node.quasis.filter((part) => LETTER.test(part.value.raw)),
        ...node.expressions.flatMap(textsOf),
      ];
    case 'ConditionalExpression':
      return [...textsOf(node.consequent), ...textsOf(node.alternate)];
    case 'LogicalExpression':
      return [...textsOf(node.left), ...textsOf(node.right)];
    case 'BinaryExpression':
      return node.operator === '+' ? [...textsOf(node.left), ...textsOf(node.right)] : [];
    case 'ArrayExpression':
      return node.elements.flatMap(textsOf);
    case 'CallExpression':
      // ['A', 'B'].join(' ')
      return node.callee.type === 'MemberExpression' ? textsOf(node.callee.object) : [];
    case 'JSXExpressionContainer':
    case 'TSAsExpression':
    case 'TSNonNullExpression':
    case 'TSSatisfiesExpression':
      return textsOf(node.expression);
    default:
      return [];
  }
}

/** @param {import('@typescript-eslint/utils').TSESTree.JSXAttribute} attribute */
const nameOf = ({ name }) => (name.type === 'JSXIdentifier' ? name.name : name.name.name);

/** @type {Rule} */
const noTypedWords = {
  meta: {
    type: 'problem',
    schema: [],
    messages: { typed: 'Words on a screen belong in the language file (Q-25).' },
  },
  create(context) {
    /** @param {Node | null | undefined} expression */
    const check = (expression) => {
      for (const node of textsOf(expression)) {
        context.report({ node, messageId: 'typed' });
      }
    };
    return {
      JSXText(node) {
        if (LETTER.test(node.value)) {
          context.report({ node, messageId: 'typed' });
        }
      },
      ':matches(JSXElement, JSXFragment) > JSXExpressionContainer': check,
      JSXAttribute(node) {
        if (SPOKEN.test(nameOf(node))) {
          check(node.value);
        }
      },
      /** @param {import('@typescript-eslint/utils').TSESTree.AssignmentExpression} node */
      'AssignmentExpression[left.object.name="document"][left.property.name="title"]'(node) {
        check(node.right);
      },
    };
  },
};

/** @type {Rule} */
const noTypedColours = {
  meta: {
    type: 'problem',
    schema: [],
    messages: { typed: 'Colour values belong in ui-tokens. Use a role (AD-18).' },
  },
  create(context) {
    /** @param {Node} node */
    const attributeOf = (node) => {
      /** @type {Node | undefined} */
      let around = node.parent;
      while (around && around.type !== 'JSXAttribute' && around.type !== 'JSXElement') {
        around = around.parent;
      }
      return around?.type === 'JSXAttribute' ? nameOf(around) : '';
    };
    /**
     * @param {Node} node
     * @param {unknown} text
     */
    const check = (node, text) => {
      if (typeof text !== 'string') {
        return;
      }
      const attribute = attributeOf(node);
      // In a link, #add is a place on the page.
      const isLink = /^(href|to)$/.test(attribute);
      if (
        (VALUE.test(text) && !isLink) ||
        BRACKETED.test(text) ||
        (/^(style|className)$/.test(attribute) && NAMED.test(text))
      ) {
        context.report({ node, messageId: 'typed' });
      }
    };
    return {
      Literal: (node) => {
        check(node, node.value);
      },
      TemplateElement: (node) => {
        check(node, node.value.raw);
      },
    };
  },
};

export default { rules: { 'no-typed-words': noTypedWords, 'no-typed-colours': noTypedColours } };
