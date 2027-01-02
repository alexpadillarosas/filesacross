import { askWithReference, enterReferenceCode, type ReferenceRefusal } from '../../api/references';
import { moment, since, type Moment } from '../../shared/clock';
import { takeReference } from './address';
import { readReference } from './reference';

type Before =
  | { at: 'asking' }
  | {
      at: 'typing';
      /** As the emails write it. */
      reference: string;
      /** Whether this page asked for a code. Whether one was sent, nobody says. */
      wasAsked: boolean;
      /** Unknown until then. */
      rememberDays: number | undefined;
    };
/** Without cookies, it goes on where it was once they are allowed. */
export type ReferencePlace = Before | { at: 'no-cookies'; before: Before };

export interface ReferenceView {
  place: ReferencePlace;
  /** What stands in the box. It is never kept anywhere else. */
  typed: string;
  /** While something that was pressed is on its way. */
  busy: boolean;
  /** Why what was pressed didn't work. It is a new one each time, also with the same reason. */
  problem: ReferenceProblem | undefined;
  askedAgain: boolean;
}
type Why =
  Exclude<ReferenceRefusal, { result: 'no-cookies' | 'no-press' }> | { result: 'not-sent' };
export interface ReferenceProblem {
  /** The code that was typed, or asking for one. */
  about: 'code' | 'asking';
  why: Why;
}

const START: ReferenceView = {
  place: { at: 'asking' },
  typed: '',
  busy: false,
  problem: undefined,
  askedAgain: false,
};

/** Later, somebody who presses again wants another code, whatever became of the first press. */
const SAME_PRESS = 5 * 60_000;

/**
 * An Old Practice that types the Reference. The page holds it only here, and sends it with every
 * call, so nothing that the server gives out could say whether it is a real one.
 *
 * @param onOpened gets the ID of the link once the Request is open in this browser
 */
export function createReference(onOpened: (link: string) => void) {
  let view = START;
  const listeners = new Set<() => void>();
  function set(part: Partial<ReferenceView>) {
    view = { ...view, ...part };
    listeners.forEach((listener) => {
      listener();
    });
  }

  /** Goes up when everything here is forgotten, so a late answer changes nothing. */
  let round = 0;
  let isStarted = false;
  /** Something else is shown now, so a late answer opens nothing. */
  let isStopped = false;
  /** The last one without an answer. */
  let unanswered: { reference: string; press: string; at: Moment } | undefined;

  function needCookies() {
    const { place } = view;
    if (place.at !== 'no-cookies') {
      set({ place: { at: 'no-cookies', before: place }, problem: undefined });
    }
  }

  /**
   * The Back button can bring a whole page back as it was. Somebody else may sit there now, so
   * nothing that was typed is there any more.
   */
  function onShow(event: PageTransitionEvent) {
    if (event.persisted) {
      round++;
      unanswered = undefined;
      set(START);
    }
  }

  /** One call at a time. Nothing else can be pressed meanwhile. */
  async function send<T extends { result: string }>(
    about: ReferenceProblem['about'],
    work: () => Promise<T | ReferenceRefusal>,
    then: (answer: Exclude<T, ReferenceRefusal>) => void,
  ) {
    const mine = round;
    set({ busy: true, problem: undefined, askedAgain: false });
    const answer = await work().catch(() => ({ result: 'not-sent' }) as const);
    if (isStopped || mine !== round) {
      return;
    }
    set({ busy: false });
    switch (answer.result) {
      case 'no-cookies':
        needCookies();
        break;
      case 'no-press':
        set({ problem: { about, why: { result: 'not-sent' } } });
        break;
      case 'not-sent':
      case 'not-a-reference':
      case 'not-a-code':
      case 'too-busy':
      case 'wrong':
      case 'limit':
      case 'blocked':
        set({ problem: { about, why: answer as Why } });
        break;
      default:
        then(answer as Exclude<T, ReferenceRefusal>);
    }
  }

  /** The Reference in the box. Without one, the page says how it looks and asks nobody. */
  function read(): string | undefined {
    const reference = readReference(view.typed);
    if (reference === undefined) {
      set({ problem: { about: 'asking', why: { result: 'not-a-reference' } } });
    }
    return reference;
  }

  function pressFor(reference: string): string {
    const isSame = unanswered?.reference === reference && since(unanswered.at) < SAME_PRESS;
    if (!isSame || !unanswered) {
      unanswered = { reference, press: crypto.randomUUID(), at: moment() };
    }
    return unanswered.press;
  }

  function ask() {
    if (view.busy) {
      return;
    }
    const reference = view.place.at === 'typing' ? view.place.reference : read();
    if (reference === undefined) {
      return;
    }
    if (!navigator.cookieEnabled) {
      needCookies();
      return;
    }
    const again = view.place.at === 'typing' && view.place.wasAsked;
    void send(
      'asking',
      async () => {
        const mine = round;
        let answer = await askWithReference(reference, pressFor(reference));
        if (answer.result === 'no-press' && mine === round) {
          // Such as after a lost answer that brought the first cookie, in another network now.
          unanswered = undefined;
          answer = await askWithReference(reference, pressFor(reference));
        }
        if (mine === round) {
          unanswered = undefined;
        }
        return answer;
      },
      (answer) => {
        if (answer.result === 'opened') {
          onOpened(answer.link);
        } else {
          const { rememberDays } = answer;
          set({
            place: { at: 'typing', reference, wasAsked: true, rememberDays },
            askedAgain: again,
          });
        }
      },
    );
  }

  return {
    now: () => view,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    /** React does this twice in development. The second time, the address holds nothing any more. */
    start: () => {
      isStopped = false;
      if (!isStarted) {
        isStarted = true;
        set({ typed: takeReference() });
      }
      window.addEventListener('pageshow', onShow);
      return () => {
        isStopped = true;
        window.removeEventListener('pageshow', onShow);
      };
    },
    type: (typed: string) => {
      set({ typed });
    },
    ask,
    /** For one that came before, or that a colleague asked for. */
    haveCode: () => {
      const reference = view.busy ? undefined : read();
      if (reference !== undefined) {
        set({
          place: { at: 'typing', reference, wasAsked: false, rememberDays: undefined },
          problem: undefined,
        });
      }
    },
    /** Because it was the wrong one. After cookies were allowed, to where they were needed. */
    back: () => {
      if (!view.busy) {
        const { place } = view;
        set({
          place: place.at === 'no-cookies' ? place.before : { at: 'asking' },
          problem: undefined,
          askedAgain: false,
        });
      }
    },
    enter: (code: string, remember: boolean) => {
      const { place, busy } = view;
      if (busy || place.at !== 'typing') {
        return;
      }
      const { reference } = place;
      void send(
        'code',
        async () => {
          const answer = await enterReferenceCode(reference, code, remember);
          // The cookie from before can have got too old. A browser that keeps cookies brings the
          // new one now.
          return answer.result === 'no-cookies'
            ? enterReferenceCode(reference, code, remember)
            : answer;
        },
        (answer) => {
          onOpened(answer.link);
        },
      );
    },
  };
}
