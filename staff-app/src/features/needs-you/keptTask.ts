/**
 * Which filter somebody looked at, and which row they opened, for whoever comes back. Only IDs, only in
 * the memory of this page, and only until somebody is on another screen.
 */
interface KeptTask {
  /** The practice and the person. */
  whose: string;
  isCalls: boolean;
  /** Of the row that was opened, and of all rows at that moment. */
  id: string;
  ids: string[];
}

let kept: KeptTask | undefined;

export function keepTask(task: KeptTask): void {
  kept = task;
}

export const keptTask = (whose: string): KeptTask | undefined =>
  kept?.whose === whose ? kept : undefined;

export function forgetTask(): void {
  kept = undefined;
}

export const EVERYTHING = '/needs-you';
export const CALLS = '/needs-you/calls';

/** Back to the list as it was. */
export const wayBack = (whose: string): string => (keptTask(whose)?.isCalls ? CALLS : EVERYTHING);

/**
 * Where the keyboard goes on once the rows are others: the same row, or the next one that is still
 * there.
 */
export function nextOf(ids: string[], id: string, now: ReadonlySet<string>): string | undefined {
  const place = ids.indexOf(id);
  return ids.slice(Math.max(place, 0)).find((one) => now.has(one));
}
