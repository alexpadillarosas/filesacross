import { useEffect, useReducer, useRef } from 'react';
import { flushSync } from 'react-dom';
import { TooManyCalls } from '../../api/calls';
import { checkPublicForm } from '../../api/publicForms';
import {
  change,
  freshForm,
  isAnythingTyped,
  PLACES,
  stepAfter,
  stepOf,
  toSend,
  wrongIn,
  type Place,
  type Step,
  type Typed,
} from './form';

/**
 * What the browser remembers about a place. The address is always the same, and nothing that
 * somebody typed is in it.
 */
interface Entry {
  /** Made up by this page for one form, and sent to nobody. */
  form: string;
  place: number;
  /** Whether the next button leads to the whole form from there. */
  isCorrecting: boolean;
}

/** An entry of another form, such as one that was cleared, counts as the first page. */
function entryIn(state: unknown, form: string): Entry {
  const entry = state as Partial<Entry> | null;
  return entry?.form === form
    ? { form, place: entry.place ?? 0, isCorrecting: entry.isCorrecting ?? false }
    : { form, place: 0, isCorrecting: false };
}

const WHOLE = PLACES.indexOf('whole');

/**
 * The form on the public page. What somebody types is here and nowhere else, so it is gone with the
 * page. Each step is one entry in the browser's history, so "back" goes one step back.
 *
 * @param isStillOpen asks whether the same can be sent once more
 */
export function useForm(page: string, isStillOpen: () => Promise<boolean>) {
  const [state, dispatch] = useReducer(change, undefined, freshForm);
  const { typed, at, isCorrecting, isBusy } = state;
  const isTyped = isAnythingTyped(typed);
  /** Goes up with everything that makes an answer of the server one about something else. */
  const turn = useRef(0);
  /** Which entries of the browser's history belong to this form. */
  const own = useRef('');

  const remember = (step: Step, correcting = false) => {
    const entry: Entry = {
      ...{ form: own.current, place: PLACES.indexOf(step), isCorrecting: correcting },
    };
    window.history.pushState(entry, '');
  };
  /** What is still on its way is for a form that nobody sees any more. */
  const forget = () => {
    turn.current++;
  };
  const beginEntries = () => {
    forget();
    own.current = crypto.randomUUID();
    const entry: Entry = { form: own.current, place: 0, isCorrecting: false };
    window.history.replaceState(entry, '');
  };

  async function check(now: Typed, from: Place = at) {
    const mine = ++turn.current;
    dispatch({ is: 'send' });
    const ask = () => checkPublicForm(page, toSend(now));
    try {
      let answer = await ask();
      if (answer === 'not-available' && (await isStillOpen())) {
        answer = await ask();
      }
      if (mine !== turn.current) {
        return;
      }
      if (answer === 'not-available') {
        // The page says so itself, unless it is open again by now.
        dispatch({ is: 'fail', failed: {} });
      } else if ('ready' in answer) {
        remember('whole');
        dispatch({ is: 'ready', ready: answer.ready });
      } else {
        const to = answer.wrong[0] ? stepOf(answer.wrong[0].field) : 'person';
        if (to !== from) {
          remember(to, true);
        }
        dispatch({ is: 'correct', wrong: answer.wrong, to });
      }
    } catch (e) {
      if (mine === turn.current) {
        const failed = e instanceof TooManyCalls ? { wait: Math.ceil(e.wait / 60_000) } : {};
        dispatch({ is: 'fail', failed });
      }
    }
  }

  /** The browser went back or forward. */
  const onMove = (event: PopStateEvent) => {
    turn.current++;
    const { place, isCorrecting: correcting } = entryIn(event.state, own.current);
    if (place === WHOLE && !state.ready && at !== 'start' && at !== 'whole') {
      // What was corrected since then is checked first, so nobody lands on another step instead.
      remember(at, true);
      void check(typed);
    } else {
      dispatch({ is: 'moved', to: place, isCorrecting: correcting });
    }
  };
  // The newest ones, without listening anew after each letter.
  const now = useRef({ onMove, beginEntries, forget });
  useEffect(() => {
    now.current = { onMove, beginEntries, forget };
  });

  useEffect(() => {
    // Whatever was there before belonged to a form that is gone.
    now.current.beginEntries();
    const move = (event: PopStateEvent) => {
      now.current.onMove(event);
    };
    // A browser can keep the whole page, and show it again to whoever presses "back" later.
    const empty = () => {
      now.current.beginEntries();
      flushSync(() => {
        dispatch({ is: 'clear' });
      });
    };
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) {
        empty();
      }
    };
    window.addEventListener('popstate', move);
    window.addEventListener('pagehide', empty);
    window.addEventListener('pageshow', onShow);
    return () => {
      now.current.forget();
      window.removeEventListener('popstate', move);
      window.removeEventListener('pagehide', empty);
      window.removeEventListener('pageshow', onShow);
    };
  }, []);

  useEffect(() => {
    if (!isTyped) {
      return;
    }
    const ask = (event: BeforeUnloadEvent) => {
      event.preventDefault();
    };
    window.addEventListener('beforeunload', ask);
    return () => {
      window.removeEventListener('beforeunload', ask);
    };
  }, [isTyped]);

  const go = (to: Step, correcting = false) => {
    remember(to, correcting);
    dispatch({ is: 'go', to, isCorrecting: correcting });
  };

  return {
    state,
    isTyped,
    type: (part: Partial<Typed>) => {
      dispatch({ is: 'type', part });
    },
    start: () => {
      go('whom');
    },
    choose: (whom: 'me' | 'other') => {
      if (isCorrecting && whom === typed.whom) {
        void check(typed);
        return;
      }
      // Also in a correction: the name and the birth date are those of another person now, so they
      // are seen again first, and then what only this way asks for.
      dispatch({ is: 'type', part: { whom } });
      go('person');
    },
    /** @param part what changes with it */
    next: (part: Partial<Typed> = {}) => {
      if (isBusy || at === 'start') {
        return;
      }
      const all = { ...typed, ...part };
      if (Object.keys(part).length > 0) {
        dispatch({ is: 'type', part });
      }
      const wrong = wrongIn(all, at);
      if (wrong.length > 0) {
        dispatch({ is: 'refuse', wrong });
        return;
      }
      const to = stepAfter(at, all);
      if (isCorrecting || to === 'whole') {
        void check(all);
      } else {
        go(to);
      }
    },
    refuse: (wrong: ReturnType<typeof wrongIn>) => {
      dispatch({ is: 'refuse', wrong });
    },
    correct: (step: Step) => {
      go(step, true);
    },
    back: () => {
      window.history.back();
    },
    askToClear: () => {
      // An answer that comes meanwhile is for nobody.
      turn.current++;
      dispatch({ is: 'ask-to-clear' });
    },
    keep: () => {
      dispatch({ is: 'keep' });
    },
    clear: () => {
      beginEntries();
      dispatch({ is: 'clear' });
    },
  };
}

export type Form = ReturnType<typeof useForm>;
