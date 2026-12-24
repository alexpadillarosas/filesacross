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
