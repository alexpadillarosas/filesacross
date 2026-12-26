/** Two ESLint rules for the screens of the apps. scripts/guards.test.mjs tests them. */
import {
  hasColourInCss,
  hasColouredClass,
  HOLDS_COLOUR,
  isColouredStyle,
  isValue,
  MOVES,
  MOVING,
  NAMED,
  ONLY_NAME,
  STYLED,
} from './colours.mjs';

const LETTER = /\p{L}/u;

/** Attributes that a person sees or hears. */
const SPOKEN =
  /^(alt|title|label|placeholder|header|summary|message|detail|aria-(label|description|placeholder|roledescription|valuetext|braillelabel))$/;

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

const SETS = /^set(Attribute(NS)?|Property)$/;

/** @param {Node | undefined} node a name, or a text that is used as one */
const wordOf = (node) => {
  if (node?.type === 'Identifier') {
    return node.name;
  }
  return node?.type === 'Literal' ? String(node.value) : '';
};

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
    /**
     * Where a text stands: the properties around it, from the inside, the variable that it is for,
     * and the attribute with its element.
     *
     * @param {Node} node
     */
    const placeOf = (node) => {
      const place = {
        /** @type {string[]} */
        names: [],
        isVariable: false,
        attribute: '',
        /** @type {import('@typescript-eslint/utils').TSESTree.JSXOpeningElement | undefined} */
        element: undefined,
      };
      let isArgument = false;
      /** @type {Node} */
      let inner = node;
      for (let around = node.parent; around; inner = around, around = around.parent) {
        if (around.type === 'BinaryExpression' && around.operator !== '+') {
          // It is only compared with something.
          return place;
        } else if (around.type === 'Property' && around.value === inner) {
          place.names.push(wordOf(around.key));
        } else if (around.type === 'AssignmentExpression' && around.right === inner) {
          if (around.left.type === 'MemberExpression') {
            place.names.push(wordOf(around.left.property));
          } else {
            place.isVariable ||= !isArgument;
          }
        } else if (
          (around.type === 'VariableDeclarator' && around.init === inner) ||
          (around.type === 'AssignmentPattern' && around.right === inner) ||
          (around.type === 'PropertyDefinition' && around.value === inner)
        ) {
          place.isVariable ||= !isArgument;
        } else if (around.type === 'CallExpression' && around.callee !== inner) {
          isArgument = true;
          // element.setAttribute('fill', …) and element.style.setProperty('color', …)
          if (
            around.callee.type === 'MemberExpression' &&
            SETS.test(wordOf(around.callee.property)) &&
            around.arguments[0] !== inner
          ) {
            place.names.push(wordOf(around.arguments.at(-2)));
          }
        } else if (around.type === 'JSXAttribute') {
          place.attribute = nameOf(around);
          place.element = around.parent;
          return place;
        } else if (around.type === 'JSXElement' || /Function|Statement$/.test(around.type)) {
          return place;
        }
      }
      return place;
    };

    /** @param {import('@typescript-eslint/utils').TSESTree.JSXOpeningElement} element */
    const isAboutColour = ({ attributes }) =>
      attributes.some(
        (one) =>
          one.type === 'JSXAttribute' &&
          nameOf(one) === 'name' &&
          one.value?.type === 'Literal' &&
          /color/i.test(String(one.value.value)),
      );

    /**
     * @param {Node} node
     * @param {unknown} text
     */
    const check = (node, text) => {
      if (typeof text !== 'string') {
        return;
      }
      const { names, isVariable, attribute, element } = placeOf(node);
      const tag = element?.name.type === 'JSXIdentifier' ? element.name.name : '';
      const isMoving = MOVING.test(tag);
      // In a link, #add is a place on the page.
      const isLink = /^(href|to|xlinkHref)$/.test(attribute) && !isMoving;
      const holdsColour =
        names.some((name) => HOLDS_COLOUR.test(name)) ||
        HOLDS_COLOUR.test(attribute) ||
        (isMoving && MOVES.test(attribute)) ||
        (tag === 'meta' && attribute === 'content' && element && isAboutColour(element));
      const isCss = names.some((name) => /^(style|cssText)$/.test(name));
      if (
        (isValue(text) && !isLink) ||
        hasColouredClass(text) ||
        (attribute === 'className' && NAMED.test(text)) ||
        (attribute === 'style' && isColouredStyle(names[0] ?? '', text)) ||
        (holdsColour && STYLED.test(text)) ||
        (isCss && hasColourInCss(text)) ||
        (isVariable && ONLY_NAME.test(text))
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
