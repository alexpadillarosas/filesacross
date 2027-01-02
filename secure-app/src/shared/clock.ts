/** By both clocks of this device: somebody can set the one, and the other can stop while it sleeps. */
export interface Moment {
  date: number;
  running: number;
}

export const moment = (): Moment => ({ date: Date.now(), running: performance.now() });

/** The longer one counts, so that nothing stays open for too long. In milliseconds. */
export const since = ({ date, running }: Moment) =>
  Math.max(Date.now() - date, performance.now() - running);

/** What a person does with the page. What the page does by itself is something else. */
export const DOING = ['pointerdown', 'keydown', 'wheel', 'input'] as const;
