/** The field that the server knows too. A signature is drawn in it, however large the screen is. */
export const WIDTH = 1000;
export const HEIGHT = 400;

/** Each one is x, y, x, y and so on, from where the pen came down to where it left. */
export type Strokes = readonly (readonly number[])[];

/** For the "d" of a path in SVG. */
export const pathOf = (strokes: Strokes): string =>
  strokes
    .map((stroke) => {
      const [x = 0, y = 0, ...rest] = stroke;
      // A dot only shows when it is a line.
      return `M${String(x)} ${String(y)}${rest.length > 0 ? `L${rest.join(' ')}` : 'l0 0'}`;
    })
    .join('');
