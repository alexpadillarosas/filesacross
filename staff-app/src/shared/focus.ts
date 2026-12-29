/** The page itself has it when what had it is gone. A keyboard would begin at the top again. */
export const isFocusLost = () =>
  document.activeElement === null || document.activeElement === document.body;

export const heading = () => document.querySelector<HTMLElement>('h1');
