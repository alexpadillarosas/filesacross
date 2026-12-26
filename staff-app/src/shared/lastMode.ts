import type { Mode } from '@filesacross/ui-tokens/modes';

/**
 * Keeps the name of the mode in this browser, and nothing about the person. firstPaint.js reads it
 * when the next page starts, before anybody is known.
 */
export function keepMode(mode: Mode): void {
  try {
    localStorage.setItem('mode', mode);
  } catch {
    // Storage can be blocked or full. The next page then starts in another mode, and nothing else.
  }
}
