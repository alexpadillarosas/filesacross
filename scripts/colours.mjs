/** What counts as a colour value (AD-18). For eslint-screens.mjs, stylelint and check-colours.mjs. */

/** @param {string} names */
const list = (names) => names.trim().split(/\s+/).join('|');

const NAMES = list(`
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
`);

/** Colours of the computer or the browser. Some are ordinary words, so only where a colour stands. */
const SYSTEM_NAMES = list(`
  accentcolor accentcolortext activetext activeborder activecaption appworkspace background
  buttonborder buttonface buttonhighlight buttonshadow buttontext canvas canvastext captiontext
  field fieldtext graytext highlight highlighttext inactiveborder inactivecaption
  inactivecaptiontext infobackground infotext linktext mark marktext menu menutext scrollbar
  selecteditem selecteditemtext threeddarkshadow threedface threedhighlight threedlightshadow
  threedshadow visitedtext window windowframe windowtext
`);

export const FUNCTIONS = list(`
  rgb rgba hsl hsla hwb lab lch oklab oklch color color-mix light-dark device-cmyk contrast-color
`).split('|');

/** A value that is a colour wherever it stands. Not a sign such as &#160;, and no url(#boat). */
const VALUE = new RegExp(
  `(?<!&|url\\(["']?)#([\\da-f]{3,4}|[\\da-f]{6}|[\\da-f]{8})\\b|` +
    `(?<![\\w-])(${FUNCTIONS.join('|')})\\(`,
  'i',
);
/** @param {string} text */
export const isValue = (text) => VALUE.test(text);

/** The name of a colour as a word of its own, or as a part between hyphens, such as bg-white. */
export const NAMED = new RegExp(`(?<!\\w)(${NAMES})(?!\\w)`, 'i');
/** The name of a colour, and nothing else. */
export const ONLY_NAME = new RegExp(`^\\s*(${NAMES})\\s*$`, 'i');
/** The name of a colour as a whole word. */
export const PLAIN = new RegExp(`(?<![\\w-])(${NAMES})(?![\\w-])`, 'i');
/** The same, also of the computer's own colours. Only for where a colour stands. */
export const STYLED = new RegExp(`(?<![\\w-])(${NAMES}|${SYSTEM_NAMES})(?![\\w-])`, 'i');

/** Properties of a style, and attributes of HTML and SVG, where a colour can stand. */
export const HOLDS_COLOUR =
  /^(-?(webkit|moz)-?)?(fill|stroke|background(-?image)?|border(-?image(-?source)?)?|outline|(box|text)-?shadow|(backdrop-?)?filter|text-?(decoration|stroke)|mask(-?image)?|list-?style(-?image)?|border-?(top|right|bottom|left|(block|inline)(-?(start|end))?)|column-?rule|.*color|--.*)$/i;

/**
 * @param {string} property of a style
 * @param {string} value
 */
export function isColouredStyle(property, value) {
  const own = value.replace(/"[^"]*"|'[^']*'|url\([^)]*\)/g, ' ');
  return isValue(own) || PLAIN.test(own) || (HOLDS_COLOUR.test(property) && STYLED.test(own));
}

/** @param {string} css a whole style sheet, or only what stands in a style attribute */
export const hasColourInCss = (css) =>
  [...css.replace(/\/\*[\s\S]*?\*\//g, ' ').matchAll(/([\w-]+)\s*:([^;{}]+)(?=[;}]|$)/g)].some(
    ([, property = '', value = '']) => isColouredStyle(property, value),
  );

const UTILITIES = list(`
  accent bg border border-[bielrstxy] caret decoration divide drop-shadow fill from inset-ring
  inset-shadow outline placeholder ring ring-offset shadow stroke text text-shadow to via
`);
const PALETTE = list(`
  amber black blue cyan emerald fuchsia gray green indigo lime mauve mist neutral olive orange pink
  purple red rose sky slate stone taupe teal violet white yellow zinc
`);
/** One of Tailwind's own colours. */
const BUILT_IN = new RegExp(`(?<![\\w-])(${UTILITIES})-(${PALETTE})(-\\d{2,3})?(?![\\w-])`, 'i');
const COLOURS_SOMETHING = new RegExp(`^(${UTILITIES})-$`, 'i');

/**
 * Whether a text has a class of Tailwind with a colour of its own: a built-in one, or a value in
 * square brackets, where "_" stands for a space.
 *
 * @param {string} text
 */
export const hasColouredClass = (text) =>
  BUILT_IN.test(text) ||
  [...text.matchAll(/([a-z-]*)\[([^\]\s]*)\]/gi)].some(([, utility = '', inside = '']) => {
    const value = inside.replaceAll('_', ' ');
    const property = /^([\w-]+):/.exec(value)?.[1] ?? '';
    return (
      isValue(value) ||
      PLAIN.test(value) ||
      ((COLOURS_SOMETHING.test(utility) || HOLDS_COLOUR.test(property)) && STYLED.test(value))
    );
  });

/** Elements of SVG that change a colour, and their attributes that hold it. */
export const MOVING = /^(animate|set)/i;
export const MOVES = /^(from|to|by|values)$/;
