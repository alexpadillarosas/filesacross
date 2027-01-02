import type { Page } from '@playwright/test';

const APP = '**/assets/index-*.js';

/** Keeps the app itself away, so that what stays on the screen is what the browser paints first. */
export async function holdApp(page: Page): Promise<() => void> {
  let release = (): void => undefined;
  const released = new Promise<void>((resolve) => {
    release = resolve;
  });
  await page.route(APP, async (route) => {
    await released;
    await route.continue();
  });
  return release;
}

/** The colour in the corner of a picture, read by a page of its own. */
export async function cornerOf(reader: Page, picture: Buffer): Promise<string> {
  return reader.evaluate(async (data) => {
    const bytes = Uint8Array.from(atob(data), (letter) => letter.charCodeAt(0));
    const bitmap = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
    const context = new OffscreenCanvas(1, 1).getContext('2d');
    context?.drawImage(bitmap, -4, -4);
    const [red, green, blue] = context?.getImageData(0, 0, 1, 1).data ?? [];
    return `rgb(${String(red)}, ${String(green)}, ${String(blue)})`;
  }, picture.toString('base64'));
}

/**
 * Every colour in a picture, as #rrggbb.
 *
 * @param frame only the pixels so near to the edge of the picture, or all of them
 */
export async function coloursIn(
  reader: Page,
  picture: Buffer,
  frame = Infinity,
): Promise<string[]> {
  return reader.evaluate(
    async ({ data, near }) => {
      const bytes = Uint8Array.from(atob(data), (letter) => letter.charCodeAt(0));
      const bitmap = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
      const { width, height } = bitmap;
      const context = new OffscreenCanvas(width, height).getContext('2d');
      context?.drawImage(bitmap, 0, 0);
      const parts = context?.getImageData(0, 0, width, height).data ?? [];
      const found = new Set<string>();
      for (let at = 0; at < width * height; at++) {
        const [x, y] = [at % width, Math.floor(at / width)];
        if (near === null || Math.min(x, y, width - 1 - x, height - 1 - y) < near) {
          const rgb = [0, 1, 2].map((part) => (parts[at * 4 + part] ?? 0).toString(16));
          found.add(`#${rgb.map((one) => one.padStart(2, '0')).join('')}`);
        }
      }
      return [...found];
    },
    { data: picture.toString('base64'), near: Number.isFinite(frame) ? frame : null },
  );
}

/** Films every frame that Chrome shows, from now until the end. */
export async function film(
  page: Page,
): Promise<{ count: () => number; end: () => Promise<Buffer[]> }> {
  const frames: Buffer[] = [];
  const devtools = await page.context().newCDPSession(page);
  devtools.on('Page.screencastFrame', ({ data, sessionId }) => {
    frames.push(Buffer.from(data, 'base64'));
    devtools.send('Page.screencastFrameAck', { sessionId }).catch(() => undefined);
  });
  await devtools.send('Page.startScreencast', { format: 'png', everyNthFrame: 1 });
  return {
    count: () => frames.length,
    end: async () => {
      await devtools.send('Page.stopScreencast');
      await devtools.detach();
      return frames;
    },
  };
}
