import type { Page } from '@playwright/test';

/** A line in the box, from point to point, as parts of its width and height. One point is a dot. */
export async function drawLine(page: Page, line: readonly (readonly [number, number])[]) {
  const pad = page.getByRole('img', { name: /box/ });
  await pad.scrollIntoViewIfNeeded();
  if (page.context().browser()?.browserType().name() === 'webkit') {
    // The mouse of Playwright's WebKit misses its targets on some Macs.
    await pad.evaluate((element, points) => {
      const { left, top, width, height } = element.getBoundingClientRect();
      element.setPointerCapture = () => undefined;
      const send = (type: string, [x, y]: readonly [number, number] = [0, 0]) =>
        element.dispatchEvent(
          new PointerEvent(type, {
            ...{ bubbles: true, pointerId: 1, isPrimary: true, button: 0 },
            ...{ clientX: left + x * width, clientY: top + y * height },
          }),
        );
      send('pointerdown', points[0]);
      points.slice(1).forEach((point) => send('pointermove', point));
      send('pointerup', points.at(-1));
    }, line);
    return;
  }
  const box = await pad.boundingBox();
  const move = ([x, y]: readonly [number, number]) =>
    page.mouse.move((box?.x ?? 0) + x * (box?.width ?? 0), (box?.y ?? 0) + y * (box?.height ?? 0), {
      steps: 5,
    });
  for (const [place, point] of line.entries()) {
    await move(point);
    if (place === 0) {
      await page.mouse.down();
    }
  }
  await page.mouse.up();
}

/** In two lines. */
export async function draw(page: Page) {
  await drawLine(page, [
    [0.1, 0.7],
    [0.5, 0.2],
  ]);
  await drawLine(page, [
    [0.3, 0.3],
    [0.8, 0.6],
  ]);
}
