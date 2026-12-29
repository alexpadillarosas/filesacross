import { useCallback, useEffect, useState } from 'react';
import type { MapLayout } from './layout';
import { islandId, MAP, OWN_ISLAND } from './look';

/** Dotted lines from the own island to the others. Only a picture, under everything else. */
export function SeaRoutes({ layout }: { layout: MapLayout }) {
  const [lines, setLines] = useState<string[]>([]);
  const islands = layout.islands.map(({ id }) => id).join(' ');
  const draw = useCallback(() => {
    const own = centreOf(OWN_ISLAND);
    setLines(
      islands.split(' ').flatMap((id) => {
        const other = id && centreOf(islandId(id));
        return own && other ? [`M${own}L${other}`] : [];
      }),
    );
  }, [islands]);
  // An island can go somewhere else while nothing changes its size. A new observer always measures
  // once, before the page is painted, so there is one for each layout.
  useEffect(() => {
    const observer = new ResizeObserver(draw);
    for (const id of [MAP, OWN_ISLAND, ...islands.split(' ').map(islandId)]) {
      const one = document.getElementById(id);
      if (one) {
        observer.observe(one);
      }
    }
    return () => {
      observer.disconnect();
    };
  }, [draw, islands, layout]);
  return (
    <svg aria-hidden="true" className="pointer-events-none absolute inset-0 size-full">
      {lines.map((line) => (
        <path
          key={line}
          d={line}
          className="fill-none stroke-soft [stroke-dasharray:2_7] [stroke-linecap:round] [stroke-width:1.6]"
        />
      ))}
    </svg>
  );
}

/** From the corner of the Map. */
function centreOf(id: string) {
  const box = document.getElementById(id)?.getBoundingClientRect();
  const corner = document.getElementById(MAP)?.getBoundingClientRect();
  return box && corner
    ? `${String(Math.round(box.x - corner.x + box.width / 2))} ${String(Math.round(box.y - corner.y + box.height / 2))}`
    : undefined;
}
