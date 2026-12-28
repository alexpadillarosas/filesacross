import { HEIGHT, WIDTH, type Strokes } from '../../shared/strokes';

const MOST_STROKES = 200;
const MOST_POINTS = 5000;
/** A point that is nearer to the last one shows nothing new. */
const NEAR = 4;

export interface Point {
  x: number;
  y: number;
}

const within = (value: number, most: number) => Math.min(most, Math.max(0, Math.round(value)));

/** Where that is in the field. */
export const inField = (
  { clientX, clientY }: { clientX: number; clientY: number },
  box: { left: number; top: number; width: number; height: number },
): Point => ({
  x: within(((clientX - box.left) / box.width) * WIDTH, WIDTH),
  y: within(((clientY - box.top) / box.height) * HEIGHT, HEIGHT),
});

const isFull = (strokes: Strokes) =>
  strokes.reduce((sum, stroke) => sum + stroke.length / 2, 0) >= MOST_POINTS;

/** False when there is far more than any signature. Such a pen draws nothing, also when it moves. */
export const canDraw = (strokes: Strokes) => strokes.length < MOST_STROKES && !isFull(strokes);

/** The pen comes down. */
export const penDown = (strokes: Strokes, { x, y }: Point): Strokes =>
  canDraw(strokes) ? [...strokes, [x, y]] : strokes;

/** The pen moves on the last line. */
export function penMoved(strokes: Strokes, { x, y }: Point): Strokes {
  const last = strokes.at(-1);
  if (!last || isFull(strokes)) {
    return strokes;
  }
  const [lastX = 0, lastY = 0] = last.slice(-2);
  return Math.hypot(x - lastX, y - lastY) < NEAR
    ? strokes
    : [...strokes.slice(0, -1), [...last, x, y]];
}
