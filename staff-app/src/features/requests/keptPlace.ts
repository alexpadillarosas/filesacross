/**
 * How much of a list was loaded, and which row was opened, for whoever comes back to it. Only in the
 * memory of this page, and only until somebody is on another screen.
 */
interface KeptPlace {
  /** The practice, the person and the list. */
  whose: string;
  /** How many of the whole list, also when it showed only some of them. */
  rows: number;
  id: string;
  /** Whether it showed only those that must be sent again. */
  onlyThose: boolean;
}

let kept: KeptPlace | undefined;

export function keepPlace(place: KeptPlace): void {
  kept = place;
}

export const keptPlace = (whose: string): KeptPlace | undefined =>
  kept?.whose === whose ? kept : undefined;

export function forgetPlace(): void {
  kept = undefined;
}
