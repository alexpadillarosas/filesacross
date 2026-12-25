import { showMode, type Mode } from '@filesacross/ui-tokens/modes';
import { useLayoutEffect } from 'react';
import { saveMode, type StoredMode } from '../api/mode';
import { keepMode } from './lastMode';
import { useOwnChoice, type Kind } from './useOwnChoice';

const MODE: Kind<Mode, StoredMode> = {
  of: (session) => session.mode,
  save: saveMode,
  onStored: ({ value }) => {
    keepMode(value);
  },
};

/** Light or dark for the whole page. */
export function useMode(checkAgain: () => void) {
  const mode = useOwnChoice(MODE, checkAgain);
  const { shown } = mode;
  // Before the browser paints, so that nobody sees the earlier one with the new words.
  useLayoutEffect(() => {
    if (shown) {
      showMode(shown);
    }
  }, [shown]);
  return mode;
}
