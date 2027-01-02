/** What a person can choose. "system" follows the computer or phone. */
export const MODES = ['system', 'light', 'dark'] as const;
export type Mode = (typeof MODES)[number];

/** Changes the whole page at once. The rules for each name are in tokens.css. */
export function showMode(mode: Mode): void {
  if (mode === 'system') {
    delete document.documentElement.dataset.mode;
  } else {
    document.documentElement.dataset.mode = mode;
  }
}
