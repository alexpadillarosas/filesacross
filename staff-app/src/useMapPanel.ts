import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router';
import { keepPanel } from './features/map/keptMap';
import { focusOn, keepHeight, placeAt, showSideways, type OnMap } from './features/map/look';
import { panelHeading } from './shared/focus';

/** The address without a panel. */
const MAP_ALONE = '/map';

/** Somebody pressed here. Another one each time. */
interface Move {
  /** The address that it leads to. */
  to: string;
  /** What was pressed, or what they go back to. */
  place: OnMap;
}

/**
 * What is open beside the Map, which stands in the address. A press leads the keyboard to its heading,
 * and closing leads it back. An address that was opened leaves it at the beginning of the page.
 *
 * @param whose the practice and the person
 * @param isMapThere whether the Map is drawn
 */
export function useMapPanel(whose: string, isMapThere: boolean) {
  const { request, entry } = useParams();
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const [move, setMove] = useState<Move>();
  const isOpen = request !== undefined || (entry !== undefined && isMapThere);
  useEffect(() => {
    keepPanel(whose, pathname === MAP_ALONE ? undefined : pathname, request);
  }, [whose, pathname, request]);

  /** Where the rest of the page was, just before it changes. */
  const stay = useRef<() => void>(undefined);
  const done = useRef<Move>(undefined);
  const go = useCallback((to: string, place: OnMap) => {
    stay.current = keepHeight(place);
    setMove({ to, place });
  }, []);
  const onOpen = useCallback(
    (place: OnMap) => {
      go(
        place.boat === undefined ? `/map/old-practice/${place.island ?? ''}` : `/map/${place.boat}`,
        place,
      );
    },
    [go],
  );
  useLayoutEffect(() => {
    if (move?.to !== pathname || done.current === move) {
      return;
    }
    done.current = move;
    stay.current?.();
    stay.current = undefined;
    if (move.to === MAP_ALONE) {
      focusOn(move.place);
    } else {
      panelHeading()?.focus();
    }
  }, [move, pathname]);
  useLayoutEffect(() => {
    if (!isOpen || !isMapThere) {
      return;
    }
    const place = { boat: request, island: entry };
    showSideways(place);
    let width = window.innerWidth;
    const resized = () => {
      // Whoever moved the Map sideways themselves keeps that until the width is another one.
      if (window.innerWidth !== width) {
        width = window.innerWidth;
        showSideways(place);
      }
    };
    window.addEventListener('resize', resized);
    return () => {
      window.removeEventListener('resize', resized);
    };
  }, [isOpen, isMapThere, request, entry]);

  /**
   * @param island of the Request, where its boat has gone
   * @param from what has the keyboard on the Map, and keeps it
   */
  const close = useCallback(
    (island?: string, from?: Element) => {
      const known = move?.to === pathname ? move.place.island : undefined;
      const opened = { boat: request, island: island ?? entry ?? known };
      go(MAP_ALONE, from ? placeAt(from) : opened);
      void navigate(MAP_ALONE, { replace: true });
    },
    [go, navigate, move, pathname, request, entry],
  );
  return { request, entry, isOpen, onOpen, close, closed: isOpen ? undefined : move?.place };
}
