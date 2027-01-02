import { LAVENDER, showPalette, type Palette } from '@filesacross/ui-tokens/palettes';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef } from 'react';
import { savePalette, type PaletteChoice, type StoredPalette } from '../api/palette';
import type { FoundSession } from '../api/session';
import { endOfKept, keepPalette, onPaletteRemoved, removePalette } from './lastPalette';
import { useOwnChoice, type Kind } from './useOwnChoice';

interface Mark {
  choice: number;
  removals: number;
}

/** A press shows before the server has answered. */
function paletteFor(chosen: PaletteChoice, known: StoredPalette): Palette {
  if (chosen === known.value) {
    return known.shown;
  }
  return chosen === 'practice' ? known.start : chosen;
}

/** The palette of the whole page, and of the next one that this browser opens for this person. */
export function usePalette(checkAgain: () => void) {
  /**
   * When the session ends, as long as this browser may keep a copy. After a sign-out in any tab, only
   * an answer to a later question allows it again. So a late one never brings back what was removed.
   */
  const keepUntil = useRef<number>(undefined);
  const removals = useRef(0);
  const kind = useMemo<Kind<PaletteChoice, StoredPalette>>(
    () => ({
      of: (session) => session.palette,
      save: savePalette,
      onStored: ({ shown }) => {
        if (keepUntil.current !== undefined) {
          keepPalette(shown, keepUntil.current);
        }
      },
    }),
    [],
  );
  const choice = useOwnChoice(kind, checkAgain);
  const {
    shown: chosen,
    known,
    found: choiceFound,
    mark: markChoice,
    forget: forgetChoice,
  } = choice;
  const shown = known && chosen && paletteFor(chosen, known);

  // As for the mode. A page without anybody signed in, such as an invitation, is always Lavender.
  useLayoutEffect(() => {
    if (shown) {
      showPalette(shown);
      return () => {
        showPalette(LAVENDER);
      };
    }
    return undefined;
  }, [shown]);

  const stopKeeping = useCallback(() => {
    removals.current++;
    keepUntil.current = undefined;
  }, []);
  useEffect(() => onPaletteRemoved(stopKeeping), [stopKeeping]);

  /** Nobody is signed in here any more. Nothing of the last person stays, on the page or behind it. */
  const forget = useCallback(() => {
    stopKeeping();
    removePalette();
    forgetChoice();
    showPalette(LAVENDER);
  }, [forgetChoice, stopKeeping]);

  // A page that starts without the server has the colours of the copy. They end when it says, also
  // when no answer ever comes. After an answer, useSession knows the end.
  const isKnown = known !== undefined;
  useEffect(() => {
    const end = isKnown ? undefined : endOfKept();
    if (end === undefined) {
      return;
    }
    // A short step each time, as in useSession.
    const clock = setInterval(() => {
      if (Date.now() >= end) {
        clearInterval(clock);
        forget();
      }
    }, 1000);
    return () => {
      clearInterval(clock);
    };
  }, [isKnown, forget]);

  const mark = useCallback(
    (): Mark => ({ choice: markChoice(), removals: removals.current }),
    [markChoice],
  );
  /**
   * @param asked what `mark` gave before the question
   * @param endAt when the session ends
   */
  const found = useCallback(
    (session: FoundSession, asked: Mark, endAt: number) => {
      if (asked.removals === removals.current) {
        keepUntil.current = endAt;
      }
      choiceFound(session, asked.choice);
    },
    [choiceFound],
  );
  return { ...choice, start: known?.start, mark, found, forget };
}
