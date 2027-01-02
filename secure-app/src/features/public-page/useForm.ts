import { useEffect, useReducer, useRef } from 'react';
import { flushSync } from 'react-dom';
import { TooManyCalls } from '../../api/calls';
import type { Signature } from '../../api/forms';
import {
  askForPageCode,
  checkPublicForm,
  enterPageCode,
  signPublicForm,
  type WrongInForm,
} from '../../api/publicForms';
import {
  addressOf,
  change,
  freshForm,
  isAnythingTyped,
  isConfirmed,
  placeOf,
  stepAfter,
  stepOf,
  toSend,
  wrongIn,
  type Doing,
  type Place,
  type Step,
  type Trouble,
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

const WHOLE = placeOf('whole');

const minutesOf = (e: TooManyCalls) => Math.ceil(e.wait / 60_000);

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
  /** What is typed by now, for an answer that comes late. */
  const newest = useRef(typed);
  /** Which entries of the browser's history belong to this form. */
  const own = useRef('');

  const remember = (step: Step, correcting = false) => {
    const entry: Entry = {
      ...{ form: own.current, place: placeOf(step), isCorrecting: correcting },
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

  /** Once more when the page was only opened anew meanwhile. Nothing was done the first time. */
  async function twice<T>(ask: () => Promise<T | 'not-available'>) {
    const answer = await ask();
    return answer === 'not-available' && (await isStillOpen()) ? ask() : answer;
  }

  function mustCorrect(wrong: readonly WrongInForm[], from: Place) {
    const to = wrong[0] ? stepOf(wrong[0].field) : 'person';
    if (to !== from) {
      remember(to, true);
    }
    dispatch({ is: 'correct', wrong, to });
  }

  async function check(now: Typed, from: Place = at) {
    const mine = ++turn.current;
    dispatch({ is: 'send' });
    try {
      const answer = await twice(() => checkPublicForm(page, toSend(now)));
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
        mustCorrect(answer.wrong, from);
      }
    } catch (e) {
      if (mine === turn.current) {
        const failed = e instanceof TooManyCalls ? { wait: minutesOf(e) } : {};
        dispatch({ is: 'fail', failed });
      }
    }
  }

  /**
   * Something after the whole form.
   *
   * @param take the answer, and whether somebody still waits for it. Not called for another form
   * @param unknown what is said when nobody knows what became of it
   */
  async function ask<T>(
    doing: Doing,
    work: () => Promise<T | 'not-available'>,
    take: (answer: T, isHere: boolean) => void,
    unknown: Trouble,
  ) {
    const mine = ++turn.current;
    const whose = own.current;
    const fail = (trouble: Trouble) => {
      if (mine === turn.current) {
        dispatch({ is: 'trouble', trouble });
      }
    };
    dispatch({ is: 'send', doing });
    try {
      const answer = await twice(work);
      if (answer === 'not-available') {
        // The page says so itself, unless it is open again by now.
        fail(unknown);
      } else if (whose === own.current) {
        take(answer, mine === turn.current);
      }
    } catch (e) {
      fail(
        e instanceof TooManyCalls ? { is: 'too-busy', about: doing, wait: minutesOf(e) } : unknown,
      );
    }
    if (doing === 'sign' && whose === own.current) {
      dispatch({ is: 'heard' });
    }
  }

  function askForCode() {
    const email = addressOf(typed);
    void ask(
      'ask',
      () => askForPageCode(page, typed.form, email),
      (answer, isHere) => {
        if (answer === 'limit') {
          if (isHere) {
            dispatch({ is: 'trouble', trouble: { is: 'limit' } });
          }
        } else if (answer === 'wrong-address') {
          if (!isHere) {
            return;
          }
          const field = typed.whom === 'other' ? 'SIGNER_EMAIL' : 'EMAIL';
          mustCorrect([{ field, fault: 'WRONG' }], at);
        } else {
          if (isHere && at !== 'code') {
            remember('code');
          }
          dispatch({ is: 'asked', email, code: answer, isHere });
        }
      },
      { is: 'not-asked' },
    );
  }

  function enterCode(code: string) {
    const digits = code.replace(/\s/g, '');
    if (!/^\d{6}$/.test(digits)) {
      // It can't be right, so it isn't one of the few tries.
      dispatch({ is: 'trouble', trouble: { is: 'not-a-code' } });
      return;
    }
    const email = addressOf(typed);
    void ask(
      'enter',
      () => enterPageCode(page, typed.form, email, digits),
      (answer, isHere) => {
        if (answer === 'right') {
          if (isHere) {
            // There is nothing to go back to: the code is used up.
            const entry: Entry = {
              ...{ form: own.current, place: placeOf('confirm'), isCorrecting: false },
            };
            window.history.replaceState(entry, '');
          }
          // Also for whoever went on meanwhile, because it doesn't work a second time.
          dispatch({ is: 'confirmed', email, isHere });
        } else if (isHere) {
          const trouble: Trouble =
            answer === 'wrong' ? { is: 'wrong-code' } : { is: 'blocked', minutes: answer.blocked };
          dispatch({ is: 'trouble', trouble });
        }
      },
      { is: 'not-entered' },
    );
  }

  function sign(signature: Signature) {
    const { ready } = state;
    if (!ready || isBusy) {
      return;
    }
    const sent = toSend(typed);
    void ask(
      'sign',
      () => signPublicForm(page, sent, ready.fingerprint, signature),
      (answer, isHere) => {
        if (answer === 'signed' || answer === 'signed-before') {
          // Also for whoever went back meanwhile, because the practice has it now. What they
          // corrected since isn't in it.
          const isSame = JSON.stringify(sent) === JSON.stringify(toSend(newest.current));
          beginEntries();
          dispatch({ is: 'signed', as: answer === 'signed' && isSame ? 'now' : 'before' });
        } else if (!isHere) {
          return;
        } else if (answer === 'code-needed') {
          remember('address');
          dispatch({ is: answer });
        } else if (answer === 'too-many-tries') {
          dispatch({ is: 'trouble', trouble: { is: answer } });
        } else if ('changed' in answer) {
          remember('whole');
          dispatch({ is: 'changed', now: answer.changed });
        } else if ('wrong' in answer) {
          mustCorrect(answer.wrong, at);
        } else {
          dispatch({ is: 'trouble', trouble: { is: 'missing', missing: answer.missing } });
        }
      },
      { is: 'unsure' },
    );
  }

  /** The browser went back or forward. */
  const onMove = (event: PopStateEvent) => {
    turn.current++;
    const { place, isCorrecting: correcting } = entryIn(event.state, own.current);
    if (place >= WHOLE && !state.ready && at !== 'start' && placeOf(at) < WHOLE) {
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
    newest.current = typed;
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
      if (isBusy) {
        return;
      }
      switch (at) {
        case 'whole':
          go(isConfirmed(state) ? 'confirm' : 'address');
          return;
        case 'address':
          if (isConfirmed(state)) {
            go('confirm');
          } else {
            askForCode();
          }
          return;
        case 'start':
        case 'code':
        case 'confirm':
        case 'sign':
          // They have buttons of their own.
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
    toWhole: () => {
      go('whole');
    },
    /** One that was asked for before. */
    toCode: () => {
      go('code');
    },
    sendAnotherCode: () => {
      if (!isBusy) {
        askForCode();
      }
    },
    enterCode: (code: string) => {
      if (!isBusy) {
        enterCode(code);
      }
    },
    /** The name and the date of birth are right. */
    confirm: () => {
      go('sign');
    },
    sign,
    askToClear: () => {
      if (state.onTheirWay > 0) {
        // The practice can have it by now, so nobody may believe that all of it is gone.
        return;
      }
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
