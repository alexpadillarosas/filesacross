import { heading, isFocusLost } from '../../shared/focus';

/** What was on the Map just before something else is drawn. */
export interface Look {
  /** Of each boat, from the corner of the Map. */
  boats: Map<string, { place: string | undefined; x: number; y: number }>;
  /** The boat with the keyboard, and the Old Practice that it belongs to. */
  focused?: { boat: string; island: string } | undefined;
  /** Something on the page had the keyboard. */
  hadFocus: boolean;
}

export const MAP = 'map-of-requests';
export const OWN_ISLAND = 'own-island';
export const islandId = (oldPractice: string) => `island-${oldPractice}`;

const DURATION = 1800;

const boatsOn = (map: HTMLElement) => map.querySelectorAll<HTMLElement>('[data-boat]');

export function lookAtMap(): Look {
  const map = document.getElementById(MAP);
  const boats: Look['boats'] = new Map();
  if (!map) {
    return { boats, hadFocus: !isFocusLost() };
  }
  const corner = map.getBoundingClientRect();
  for (const boat of boatsOn(map)) {
    const { x, y } = boat.getBoundingClientRect();
    const { boat: id = '', place } = boat.dataset;
    boats.set(id, { place, x: x - corner.x, y: y - corner.y });
  }
  const { boat, island } =
    document.activeElement?.closest<HTMLElement>('[data-boat]')?.dataset ?? {};
  return { boats, hadFocus: !isFocusLost(), ...(boat && island && { focused: { boat, island } }) };
}

let moving: Animation[] = [];

/** Somebody wants less motion while boats are on their way. */
export function stopMoving(): void {
  for (const animation of moving) {
    animation.cancel();
  }
  moving = [];
}

/** Boats go from where they were to where they are, but only when that is another place. */
export function moveFrom({ boats }: Look): void {
  const map = document.getElementById(MAP);
  if (!map || matchMedia('(prefers-reduced-motion: reduce)').matches) {
    return;
  }
  const corner = map.getBoundingClientRect();
  moving = moving.filter(({ playState }) => playState === 'running');
  for (const boat of boatsOn(map)) {
    const was = boats.get(boat.dataset.boat ?? '');
    if (was && was.place !== boat.dataset.place) {
      const { x, y } = boat.getBoundingClientRect();
      const [right, down] = [was.x - (x - corner.x), was.y - (y - corner.y)];
      moving.push(
        boat.animate(
          [
            { transform: `translate(${String(right)}px, ${String(down)}px)` },
            { transform: 'translate(0, 0)' },
          ],
          { duration: DURATION, easing: 'cubic-bezier(0.4, 0, 0.2, 1)' },
        ),
      );
    }
  }
}

const linkOf = (id: string) => {
  const map = document.getElementById(MAP);
  const boat = [...(map ? boatsOn(map) : [])].find((one) => one.dataset.boat === id);
  return boat?.querySelector('a');
};

/** Somebody was at this Request before the Map was here, and hasn't gone on. */
export function startAtBoat(id: string): void {
  if (isFocusLost() || document.activeElement === heading()) {
    linkOf(id)?.focus();
  }
}

/** A boat in another place is another element, so the keyboard would be back at the top. */
export function keepFocus({ focused, hadFocus }: Look): void {
  if (hadFocus && isFocusLost()) {
    placeOf(focused)?.focus({ preventScroll: true });
  }
}

/** What somebody was at. Without a Request it is only the island. */
export interface OnMap {
  boat?: string | undefined;
  island?: string | undefined;
}

/**
 * Its boat, or its row where there is a list in place of the Map. When that has gone its island, then
 * the own one. Without any of them, what the page begins with.
 */
const placeOf = ({ boat, island }: OnMap = {}): HTMLElement | null =>
  (boat === undefined ? null : (linkOf(boat) ?? document.getElementById(boat))) ??
  (island === undefined ? null : document.getElementById(islandId(island))) ??
  document.getElementById(OWN_ISLAND) ??
  heading();

/** What somebody is at now. Without a boat or an island it is the own one. */
export function placeAt(element: Element): OnMap {
  const { boat, island } = element.closest<HTMLElement>('[data-boat]')?.dataset ?? {};
  if (boat !== undefined) {
    return { boat, island };
  }
  const link = element.closest(`[id^="${islandId('')}"]`);
  return link ? { island: link.id.slice(islandId('').length) } : {};
}

/** Goes on there, once a panel is closed. */
export function focusOn(place: OnMap): void {
  placeOf(place)?.focus();
}

const topOf = ({ boat, island }: OnMap) =>
  (
    (boat === undefined ? null : linkOf(boat)) ??
    (island === undefined ? null : document.getElementById(islandId(island)))
  )?.getBoundingClientRect().top;

/**
 * Looks how high it is in the window. What it gives brings it back there, after the Map got another
 * width and so another height.
 */
export function keepHeight(place: OnMap): () => void {
  const before = topOf(place);
  return () => {
    const after = topOf(place);
    if (before !== undefined && after !== undefined && Math.abs(after - before) >= 1) {
      window.scrollBy({ top: after - before, behavior: 'instant' });
    }
  };
}

/** The box around the Map, which can be moved sideways where a panel takes a part of its room. */
export const MAP_BOX = 'box-of-map';

export function showSideways({ boat, island }: OnMap): void {
  const box = document.getElementById(MAP_BOX);
  const one =
    boat === undefined
      ? island === undefined
        ? null
        : document.getElementById(islandId(island))
      : linkOf(boat);
  if (!box || !one) {
    return;
  }
  const [around, inside] = [box.getBoundingClientRect(), one.getBoundingClientRect()];
  const gap = 16;
  if (inside.left < around.left + gap) {
    box.scrollLeft -= around.left + gap - inside.left;
  } else if (inside.right > around.right - gap) {
    box.scrollLeft += inside.right - around.right + gap;
  }
}
