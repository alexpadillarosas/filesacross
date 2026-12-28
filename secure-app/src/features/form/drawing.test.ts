import { describe, expect, it } from 'vitest';
import { pathOf, type Strokes } from '../../shared/strokes';
import { inField, penDown, penMoved } from './drawing';

describe('a drawing', () => {
  it('is in the same field, however large the box on the screen is', () => {
    const box = { left: 20, top: 100, width: 500, height: 200 };
    expect(inField({ clientX: 20, clientY: 100 }, box)).toEqual({ x: 0, y: 0 });
    expect(inField({ clientX: 270.2, clientY: 200 }, box)).toEqual({ x: 500, y: 200 });
    // A finger that leaves the box draws along its edge.
    expect(inField({ clientX: 900, clientY: 5 }, box)).toEqual({ x: 1000, y: 0 });
  });

  it('has a line for each time that the pen came down', () => {
    let strokes = penDown([], { x: 10, y: 10 });
    strokes = penMoved(strokes, { x: 50, y: 60 });
    // Too near to show anything new.
    strokes = penMoved(strokes, { x: 51, y: 61 });
    strokes = penDown(strokes, { x: 100, y: 20 });
    expect(strokes).toEqual([
      [10, 10, 50, 60],
      [100, 20],
    ]);
    expect(pathOf(strokes)).toBe('M10 10L50 60M100 20l0 0');
  });

  it('never has more than the server takes', () => {
    let strokes: Strokes = [];
    for (let count = 0; count < 250; count++) {
      strokes = penDown(strokes, { x: count, y: 0 });
    }
    expect(strokes).toHaveLength(200);
    strokes = penDown([], { x: 0, y: 0 });
    for (let count = 1; count < 6000; count++) {
      strokes = penMoved(strokes, { x: count % 2 ? 1000 : 0, y: 0 });
    }
    expect(strokes.flat()).toHaveLength(10_000);
    expect(penDown(strokes, { x: 1, y: 1 })).toBe(strokes);
  });

  it('begins with a pen that came down', () => {
    expect(penMoved([], { x: 1, y: 1 })).toEqual([]);
    expect(pathOf([])).toBe('');
  });
});
