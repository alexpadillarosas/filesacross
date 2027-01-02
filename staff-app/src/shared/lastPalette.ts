import { LAVENDER, type Palette } from '@filesacross/ui-tokens/palettes';

/**
 * A cookie without an age, because the browser forgets it when it closes, as the one of the session.
 * Nothing that stays longer may tell the next person who was here. The server doesn't read it.
 */
const NAME = '__Host-palette';
const RULES = 'Path=/; Secure; SameSite=Strict';
/** Each answer gives a slightly different end. In whole minutes it stays the same text. */
const MINUTE = 60_000;

/** Open while the page asks who is signed in. It tells every tab but its own. */
let otherTabs: BroadcastChannel | undefined;

const removeCopy = () => {
  document.cookie = `${NAME}=; ${RULES}; Max-Age=0`;
};
const copyNow = () =>
  document.cookie
    .split('; ')
    .find((one) => one.startsWith(`${NAME}=`))
    ?.slice(NAME.length + 1);

/**
 * Keeps the name of the palette until the session ends, and nothing about the person. firstPaint.js
 * reads it when the next page starts, and leaves out one that is too old. Lavender needs no copy.
 *
 * @param endAt when the session ends, by the clock of this computer
 */
export function keepPalette(palette: Palette, endAt: number): void {
  if (palette === LAVENDER) {
    removeCopy();
    return;
  }
  const copy = `${palette}.${String(Math.floor(endAt / MINUTE) * MINUTE)}`;
  document.cookie = `${NAME}=${copy}; ${RULES}`;
  // Cookies can be blocked, which no error says. Nothing older may stay then.
  if (copyNow() !== copy) {
    removeCopy();
  }
}

/** The end that was kept with the palette, if there is one. */
export function endOfKept(): number | undefined {
  const end = Number(copyNow()?.split('.')[1]);
  return end > 0 ? end : undefined;
}

/** Whoever uses this browser next must not see it, in any tab. */
export function removePalette(): void {
  removeCopy();
  otherTabs?.postMessage('removed');
}

/** Calls back when another tab removed it, because nobody is signed in there any more. */
export function onPaletteRemoved(removed: () => void): () => void {
  const channel = new BroadcastChannel('palette');
  channel.onmessage = () => {
    // This tab may have kept it again before it heard of it.
    removeCopy();
    removed();
  };
  otherTabs = channel;
  return () => {
    channel.close();
    if (otherTabs === channel) {
      otherTabs = undefined;
    }
  };
}
