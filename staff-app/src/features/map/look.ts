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
  if (!hadFocus || !isFocusLost()) {
    return;
  }
  const place =
    (focused && (linkOf(focused.boat) ?? document.getElementById(islandId(focused.island)))) ??
    document.getElementById(OWN_ISLAND) ??
    heading();
  place?.focus({ preventScroll: true });
}
