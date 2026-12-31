import type { Slots } from './layout';

/**
 * Where the islands of a practice stand, and what was open beside its Map. Only in the memory of this
 * page, and only for the same person. Nothing in it says who a Patient is.
 */
interface KeptMap {
  /** The practice and the person. */
  whose: string;
  slots: Slots;
  /** The address of the open panel. */
  open?: string | undefined;
  /** The Request in it, and its SigningPack once that is known. */
  request?: string | undefined;
  pack?: string | undefined;
}

let kept: KeptMap | undefined;

const of = (whose: string): KeptMap => (kept?.whose === whose ? kept : { whose, slots: new Map() });

export const keptSlots = (whose: string): Slots => of(whose).slots;

export function keepSlots(whose: string, slots: Slots): void {
  kept = { ...of(whose), slots };
}

/**
 * Where the Map goes on. It never opens another Request than the one that somebody comes from, because
 * that would count as viewed.
 *
 * @param pack of the form that they are at, or nothing for a new one
 */
export function keptPanel(whose: string, pack: string | undefined): string | undefined {
  const { open, request, pack: own } = of(whose);
  return request !== undefined && pack !== undefined && pack !== own ? undefined : open;
}

export function keepPanel(whose: string, open: string | undefined, request?: string): void {
  const before = of(whose);
  const pack = request !== undefined && request === before.request ? before.pack : undefined;
  kept = { ...before, open, request, pack };
}

/** Of the Request in the panel. */
export function keepPack(whose: string, request: string, pack: string): void {
  if (kept?.whose === whose && kept.request === request) {
    kept = { ...kept, pack };
  }
}

/** The islands stay where they are. */
export function forgetPanel(): void {
  kept = kept && { ...kept, open: undefined, request: undefined, pack: undefined };
}

/** Somebody opened a Request on its own page, or a form. With another one the panel is over. */
export function forgetPanelOfOthers(now: {
  request?: string | undefined;
  pack?: string | undefined;
}) {
  const isSame =
    now.request === undefined ? kept?.pack === now.pack : kept?.request === now.request;
  if (kept?.request !== undefined && !isSame) {
    forgetPanel();
  }
}

/** Somebody signed out. */
export function forgetMap(): void {
  kept = undefined;
}
