import { openPublicPage, stayOnPublicPage, type OpenPage } from '../../api/publicPages';
import { DOING, moment, since, type Moment } from '../../shared/clock';

export type PagePlace =
  | { at: 'opening' }
  /** The server didn't answer. */
  | { at: 'not-opened' }
  | { at: 'not-available' }
  | { at: 'shown'; page: OpenPage };

export interface PageView {
  place: PagePlace;
  /** Once it is due. The last one is about the longest time, which nothing makes longer. */
  warning: { minutes: number; isLast: boolean } | undefined;
  /** Somebody asked for more time, and the server didn't answer. */
  unreachable: boolean;
  /**
   * Goes up when the visit is over. Whatever was typed before belongs to nobody any more, and is
   * thrown away. Another secret for the same visit, such as from a second window, changes nothing.
   */
  round: number;
}

/** In milliseconds, between two times that the server hears that somebody is there. */
const BETWEEN = 60_000;
/** Sooner while nothing was heard, because the time goes on. */
const BETWEEN_TRIES = 5_000;

const START: PageView = {
  place: { at: 'opening' },
  warning: undefined,
  unreachable: false,
  round: 0,
};

export type PageVisit = ReturnType<typeof createPageVisit>;

/**
 * The public page of a practice in this browser. When nobody did anything for too long, it begins
 * again with its first page. Nothing there is secret, so it stays in sight, and whoever comes next
 * opens it again by using it.
 */
export function createPageVisit(address: string) {
  let view = START;
  const listeners = new Set<() => void>();
  /** When the last good answer was asked for. Nothing while it isn't open. */
  let asked: Moment | undefined;
  /** When the server was asked last, whatever became of it. */
  let triedAt: Moment | undefined;
  /** What the server is being asked at the moment. */
  let asking: Promise<void> | undefined;
  /** Somebody has read that the longest time is nearly over. */
  let hasSeenLast = false;
  let isStopped = false;

  function set(changed: Partial<PageView>) {
    view = { ...view, ...changed };
    listeners.forEach((listener) => {
      listener();
    });
  }

  function ask(work: () => Promise<OpenPage | 'not-available'>) {
    asking = answered(work).finally(() => {
      asking = undefined;
    });
    return asking;
  }

  async function answered(work: () => Promise<OpenPage | 'not-available'>) {
    const at = moment();
    triedAt = at;
    const answer = await work().catch(() => undefined);
    if (isStopped) {
      return;
    }
    if (answer === undefined) {
      if (view.place.at === 'opening') {
        set({ place: { at: 'not-opened' } });
      } else {
        set({ unreachable: view.warning !== undefined });
      }
    } else if (answer === 'not-available') {
      asked = undefined;
      set({ place: { at: answer }, warning: undefined, unreachable: false });
    } else {
      const isAnother =
        asked !== undefined && view.place.at === 'shown' && view.place.page.visit !== answer.visit;
      asked = at;
      hasSeenLast &&= !answer.canStay;
      set({
        place: { at: 'shown', page: answer },
        warning: undefined,
        unreachable: false,
        round: view.round + (isAnother ? 1 : 0),
      });
    }
  }

  const open = () => ask(() => openPublicPage(address));

  /** What can't go on can perhaps be opened again: its time was over, and nothing else happened. */
  async function stay(page: string) {
    const answer = await stayOnPublicPage(page);
    return answer === 'not-available' ? openPublicPage(address) : answer;
  }

  const again = (page: string) => (asked ? ask(() => stay(page)) : open());

  /**
   * Another window of this browser can have opened the page again at the same moment, and then the
   * server didn't know the secret that was sent.
   *
   * @returns whether it is still the same visit, so that the same can be asked once more
   */
  async function isStillOpen() {
    const { place, round } = view;
    if (place.at !== 'shown') {
      return false;
    }
    await (asking ?? again(place.page.page));
    return view.place.at === 'shown' && view.round === round && asked !== undefined;
  }

  /** Somebody is there. */
  function goOn() {
    const { place } = view;
    if (place.at !== 'shown' || asking) {
      return;
    }
    void again(place.page.page);
  }

  const wasTriedWithin = (time: number) => triedAt !== undefined && since(triedAt) < time;

  function onDoing() {
    // The warning has its own button.
    if (
      view.warning === undefined &&
      !wasTriedWithin(asked && asked === triedAt ? BETWEEN : BETWEEN_TRIES)
    ) {
      goOn();
    }
  }

  function tick() {
    const { place } = view;
    if (place.at !== 'shown' || !asked) {
      return;
    }
    const left = place.page.secondsLeft * 1000 - since(asked);
    if (left <= 0) {
      asked = undefined;
      triedAt = undefined;
      hasSeenLast = false;
      set({ warning: undefined, unreachable: false, round: view.round + 1 });
      return;
    }
    const isLast = !place.page.canStay;
    const isDue = since(asked) >= place.page.secondsUntilWarning * 1000 && !(isLast && hasSeenLast);
    const minutes = isDue ? Math.max(1, Math.ceil(left / 60_000)) : undefined;
    if (minutes !== view.warning?.minutes) {
      set({ warning: minutes === undefined ? undefined : { minutes, isLast } });
    }
  }

  /** The practice can have switched it off meanwhile. The clocks of a hidden window can stand still. */
  function onLook() {
    if (document.visibilityState === 'visible') {
      tick();
      if (wasTriedWithin(BETWEEN_TRIES) || asking) {
        return;
      }
      if (view.place.at === 'not-available') {
        // It can be there again by now.
        void open();
      } else {
        goOn();
      }
    }
  }

  return {
    now: () => view,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    start() {
      isStopped = false;
      if (!asking) {
        void open();
      }
      const clock = setInterval(tick, 1000);
      window.addEventListener('focus', onLook);
      document.addEventListener('visibilitychange', onLook);
      DOING.forEach((one) => {
        window.addEventListener(one, onDoing, { passive: true });
      });
      return () => {
        isStopped = true;
        clearInterval(clock);
        window.removeEventListener('focus', onLook);
        document.removeEventListener('visibilitychange', onLook);
        DOING.forEach((one) => {
          window.removeEventListener(one, onDoing);
        });
      };
    },
    openAgain: () => {
      if (!asking) {
        set({ place: { at: 'opening' } });
        void open();
      }
    },
    needMoreTime: goOn,
    isStillOpen,
    /** The page stays as long as it can. */
    seenLast: () => {
      hasSeenLast = true;
      set({ warning: undefined });
    },
  };
}
