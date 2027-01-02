import { expect, type Locator, type Page } from '@playwright/test';

/** Blocks of data, and bytes in each, in the codes of the sizes 1 to 7 with the correction level M. */
const BLOCKS = [
  [1, 16],
  [1, 28],
  [1, 44],
  [2, 32],
  [2, 43],
  [4, 27],
  [4, 31],
] as const;
/** The empty border that the standard asks for, in squares. */
const BORDER = 4;

/** Which squares of the data are turned round, for each of the eight masks. */
const MASKS: ((row: number, column: number) => boolean)[] = [
  (y, x) => (y + x) % 2 === 0,
  (y) => y % 2 === 0,
  (_, x) => x % 3 === 0,
  (y, x) => (y + x) % 3 === 0,
  (y, x) => (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0,
  (y, x) => ((y * x) % 2) + ((y * x) % 3) === 0,
  (y, x) => (((y * x) % 2) + ((y * x) % 3)) % 2 === 0,
  (y, x) => (((y + x) % 2) + ((y * x) % 3)) % 2 === 0,
];

/** Squares that say nothing about the text: the corners, the lines between them, and the small marks. */
function isPattern(size: number, version: number, y: number, x: number): boolean {
  const last = size - 1;
  if ((y < 9 && x < 9) || (y < 9 && x > last - 8) || (y > last - 8 && x < 9)) {
    return true;
  }
  if (y === 6 || x === 6) {
    return true;
  }
  if (version >= 7 && ((y < 6 && x > last - 11) || (x < 6 && y > last - 11))) {
    return true;
  }
  const middle = version >= 7 ? [22] : [];
  const marks = version === 1 ? [] : [6, ...middle, size - 7];
  const near = (one: number) => marks.find((mark) => Math.abs(mark - one) <= 2);
  const [row, column] = [near(y), near(x)];
  return (
    row !== undefined &&
    column !== undefined &&
    // Where a corner is, there is none.
    !(
      (row === 6 && column === 6) ||
      (row === 6 && column === size - 7) ||
      (row === size - 7 && column === 6)
    )
  );
}

/** Reads a code without damage, by the standard (ISO/IEC 18004), and not with what drew it. */
export function readSquares(dark: boolean[][]): string {
  const size = dark.length;
  const version = (size - 17) / 4;
  const at = (y: number, x: number) => dark[y]?.[x] ?? false;
  const number = (bits: boolean[]) => bits.reduce((sum, bit) => sum * 2 + Number(bit), 0);
  // The first five squares of the format: the correction level and the mask.
  const format = number([0, 1, 2, 3, 4].map((x) => at(8, x))) ^ 0b10101;
  const block = BLOCKS[version - 1];
  const mask = MASKS[format & 7];
  if (!block || !mask || format >> 3 !== 0) {
    throw new Error(`Not a code of level M in the sizes 1 to 7: ${String(size)}`);
  }
  const bits: boolean[] = [];
  let isUp = true;
  for (let right = size - 1; right > 0; right -= 2) {
    right -= right === 6 ? 1 : 0;
    for (let step = 0; step < size; step++) {
      const y = isUp ? size - 1 - step : step;
      for (const x of [right, right - 1]) {
        if (!isPattern(size, version, y, x)) {
          bits.push(at(y, x) !== mask(y, x));
        }
      }
    }
    isUp = !isUp;
  }
  const byte = (index: number) => number(bits.slice(index * 8, index * 8 + 8));
  // The blocks take turns with their bytes.
  const [blocks, length] = block;
  const data = Array.from({ length: blocks * length }, (_, index) =>
    byte((index % length) * blocks + Math.floor(index / length)),
  ).flatMap((one) => Array.from({ length: 8 }, (_, bit) => ((one >> (7 - bit)) & 1) === 1));
  if (number(data.slice(0, 4)) !== 0b0100) {
    throw new Error('Not written in bytes');
  }
  const count = number(data.slice(4, 12));
  const text = Array.from({ length: count }, (_, index) =>
    number(data.slice(12 + index * 8, 20 + index * 8)),
  );
  return new TextDecoder('utf-8', { fatal: true }).decode(Uint8Array.from(text));
}

/** What a phone reads from a picture of it: dark squares on light ones, with their border. */
export async function readQrCode(page: Page, code: Locator): Promise<string> {
  const viewBox = (await code.getAttribute('viewBox')) ?? '';
  const size = Number(viewBox.split(' ')[2]);
  const picture = (await code.screenshot()).toString('base64');
  // In a page of its own, because ours may load nothing like that.
  const reader = await page.context().newPage();
  const light = await reader.evaluate(
    async ({ picture, size }) => {
      const bytes = Uint8Array.from(atob(picture), (one) => one.charCodeAt(0));
      const image = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
      const canvas = document.createElement('canvas');
      canvas.width = image.width;
      canvas.height = image.height;
      const drawing = canvas.getContext('2d');
      drawing?.drawImage(image, 0, 0);
      return Array.from({ length: size }, (_, y) =>
        Array.from({ length: size }, (_, x) => {
          const middle = (one: number, all: number) => Math.floor(((one + 0.5) * all) / size);
          const [red = 0, green = 0, blue = 0] =
            drawing?.getImageData(middle(x, image.width), middle(y, image.height), 1, 1).data ?? [];
          return (red + green + blue) / 3;
        }),
      );
    },
    { picture, size },
  );
  await reader.close();
  const isInside = (one: number) => one >= BORDER && one < size - BORDER;
  const shades = light.flatMap((row, y) =>
    row.map((shade, x) => ({ shade, isBorder: !isInside(y) || !isInside(x) })),
  );
  expect(shades.filter(({ isBorder, shade }) => isBorder && shade < 200)).toEqual([]);
  expect(shades.filter(({ shade }) => shade > 60 && shade < 200)).toEqual([]);
  return readSquares(
    light.slice(BORDER, -BORDER).map((row) => row.slice(BORDER, -BORDER).map((one) => one < 128)),
  );
}
