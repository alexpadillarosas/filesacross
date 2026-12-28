import {
  enterLinkCode,
  leaveLink,
  lookAtLink,
  openLink,
  resumeLink,
  sendLinkCode,
  type LinkRefusal,
  type LinkResult,
  type LinkTime,
  type ShownLink,
} from '../../api/links';
import { TooManyCalls } from '../../api/calls';
import { DOING, moment, since, type Moment } from '../../shared/clock';
import { forgetLink, keepLink, partOf, takeLink } from './address';

export type LinkPlace =
  | { at: 'opening' }
  /** The server didn't answer, so nothing is thrown away. */
  | { at: 'not-opened' }
  | { at: 'unknown' }
  /** Loaded again, where it is neither open nor remembered. */
  | { at: 'lost' }
  | { at: 'no-cookies' }
  /** Nobody did anything for too long. */
  | { at: 'timed-out' }
  /** It isn't open any more, but works: somebody closed it in another window. */
  | { at: 'closed' }
  | { at: 'left' }
  /** Somebody closed it, and the server didn't say so. */
  | { at: 'not-left' }
  /** What the server says about the link, before a code or after it. */
  | { at: 'shown'; link: ShownLink; isTyping: boolean };

export interface LinkView {
  place: LinkPlace;
  /** While something that was pressed is on its way. */
  busy: boolean;
  /** Why what was pressed didn't work. It is a new one each time, also with the same reason. */
  problem: LinkProblem | undefined;
  /** What became of pressing for another code: it was sent, or an earlier one was on its way. */
  sent: 'sentAgain' | 'already' | undefined;
  /** The server doesn't answer. */
  unreachable: boolean;
  /** Somebody is there, and the server can't be told yet, because this address calls too often. */
  waiting: boolean;
  /** Once it is due, in minutes. */
  warning: number | undefined;
}
export type LinkProblem =
  /** With the code that was typed. */
  | { about: 'code'; why: Exclude<LinkRefusal, Elsewhere> | Lost }
  /** With sending one. */
  | { about: 'sending'; why: Exclude<LinkRefusal, Elsewhere> | Lost | { result: 'gone' } };
/** These lead to another screen. */
interface Elsewhere {
  result: 'refused' | 'changed' | 'no-cookies';
}
interface Lost {
  result: 'not-sent';
}

const START: LinkView = {
  place: { at: 'opening' },
  busy: false,
  problem: undefined,
  sent: undefined,
  unreachable: false,
  waiting: false,
  warning: undefined,
};

const PAUSE = 15_000;
/** While somebody waits for a code: whether it is still on its way. */
const PAUSE_FOR_CODE = 30_000;
/** So long the server can wait for the news that somebody is there. */
const BETWEEN = 15_000;
/** When the page warns already, but still not for every key. */
const BETWEEN_WARNED = 1000;
/** So close to the end by this device, the server had reached it. */
const NEARLY = 5000;

/**
 * One Request in one window. Other windows of this browser can have others open, so every call names
 * its own, and the server never takes one for another (Q-50). Another link in the same window takes
 * the place of this one. What was asked about the one before counts for nothing then, however late
 * its answer comes.
 */
export function createLink() {
  let view = START;
  const listeners = new Set<() => void>();
  function set(part: Partial<LinkView>) {
    view = { ...view, ...part };
    listeners.forEach((listener) => {
      listener();
    });
  }

  /** Only here, and never in the storage of the browser. Unknown after the page was loaded again. */
  let token: string | undefined;
  let link: string | undefined;
  let times: { asked: Moment; untilWarning: number; untilEnd: number } | undefined;
  let round = 0;
  /** Something else is shown now, so a late answer must not change the address of the page. */
  let isStopped = false;
  let asking: AbortController | undefined;
  let next: ReturnType<typeof setTimeout> | undefined;
  let isActive = false;
  /** While the news that somebody is there is on its way. */
  let isTelling = false;
  let toldAt = moment();
  /** Until this address may call again. */
  let isPaused = false;

  /** From now on, the answers to everything before count for nothing. */
  function begin(): number {
    clearTimeout(next);
    asking?.abort();
    isTelling = false;
    isPaused = false;
    return ++round;
  }

  const left = () => (times ? times.untilEnd - since(times.asked) : Infinity);

  function go(place: LinkPlace) {
    begin();
    times = undefined;
    isActive = false;
    set({ ...START, place });
  }

  function keepTime(time: LinkTime, asked: Moment) {
    times = {
      asked,
      untilWarning: time.secondsUntilWarning * 1000,
      untilEnd: time.secondsLeft * 1000,
    };
    tick();
  }

  function show(shown: ShownLink, asked: Moment, isTyping: boolean) {
    go({ at: 'shown', link: shown, isTyping });
    link = shown.link;
    keepLink(shown.link);
    if (shown.visit) {
      toldAt = asked;
      keepTime(shown.visit, asked);
    }
    later();
  }

  /**
   * Asks the server what the link is good for. Nothing is sent by email.
   *
   * @param reopens whether somebody wants that. Otherwise the page asks by itself about a link that
   *     was open, and a browser that is remembered doesn't open it again
   */
  async function open(reopens: boolean) {
    if (!navigator.cookieEnabled) {
      go({ at: 'no-cookies' });
      return;
    }
    go({ at: 'opening' });
    const mine = round;
    const asked = moment();
    const hasToken = token !== undefined;
    const work =
      token !== undefined
        ? openLink(token, reopens)
        : link !== undefined
          ? resumeLink(link, reopens)
          : undefined;
    const answer = work ? await work.catch(() => undefined) : ({ result: 'refused' } as const);
    if (mine !== round || isStopped) {
      return;
    }
    if (answer?.result === 'shown') {
      if (!reopens && answer.link.state === 'WORKS' && !answer.link.visit) {
        go({ at: 'closed' });
      } else {
        show(answer.link, asked, false);
      }
    } else if (answer?.result === 'refused') {
      go({ at: hasToken || link === undefined ? 'unknown' : 'lost' });
    } else {
      go({ at: 'not-opened' });
    }
  }

  function onAddress() {
    // Something for another part of the app, which shows it now. It is no link.
    if (partOf(window.location) !== 'link') {
      return;
    }
    const taken = takeLink();
    const isSame = taken !== undefined && 'link' in taken && taken.link === link;
    if (isSame && view.place.at !== 'lost') {
      return;
    }
    token = taken && 'token' in taken ? taken.token : undefined;
    link = taken && 'link' in taken ? taken.link : undefined;
    void open(true);
  }

  /** What somebody pressed before the link is open. */
  async function send(
    about: LinkProblem['about'],
    work: (link: string, token: string) => Promise<LinkResult>,
    then: (shown: ShownLink, asked: Moment) => void,
  ) {
    if (view.busy || link === undefined) {
      return;
    }
    if (token === undefined) {
      // The page was loaded again since the link was opened.
      go({ at: 'lost' });
      return;
    }
    const mine = begin();
    set({ busy: true, problem: undefined, sent: undefined });
    const asked = moment();
    const answer = await work(link, token).catch(() => ({ result: 'not-sent' }) as const);
    if (mine !== round || isStopped) {
      return;
    }
    set({ busy: false });
    switch (answer.result) {
      case 'shown':
        then(answer.link, asked);
        break;
      case 'changed':
        // That says why.
        void open(true);
        break;
      case 'refused':
        go({ at: 'unknown' });
        break;
      case 'no-cookies':
        go({ at: 'no-cookies' });
        break;
      default:
        set({ problem: { about, why: answer } });
    }
    // Not when that led to something else.
    if (mine === round) {
      later();
    }
  }

  function later(time = isOpen() ? PAUSE : PAUSE_FOR_CODE) {
    clearTimeout(next);
    if (isOpen() || isTyping()) {
      next = setTimeout(() => void ask(), time);
    }
  }

  const isOpen = () => view.place.at === 'shown' && Boolean(view.place.link.visit);
  const isTyping = () => view.place.at === 'shown' && view.place.isTyping;

  /**
   * While somebody waits for a code. Its email can fail, or its time ends, and then the page must
   * not go on saying that it was sent. An answer that isn't there changes nothing.
   */
  async function askAboutCode(known: string) {
    const mine = begin();
    const asked = moment();
    const answer = await openLink(known, false).catch(() => undefined);
    if (mine !== round || isStopped) {
      return;
    }
    const { place } = view;
    if (answer?.result !== 'shown' || place.at !== 'shown') {
      later();
      return;
    }
    const { link: shown } = answer;
    if (shown.state === 'WORKS' && !shown.visit && shown.codeOpen) {
      set({ place: { ...place, link: shown } });
      later();
      return;
    }
    show(shown, asked, false);
    if (shown.state === 'WORKS' && !shown.visit) {
      set({ problem: { about: 'sending', why: { result: 'gone' } } });
    }
  }

  async function ask() {
    if (view.busy || link === undefined) {
      return;
    }
    if (isTyping() && token !== undefined) {
      await askAboutCode(token);
      return;
    }
    if (!isOpen()) {
      return;
    }
    const mine = begin();
    asking = new AbortController();
    const wasActive = isActive;
    isActive = false;
    const asked = moment();
    if (wasActive) {
      isTelling = true;
      toldAt = asked;
    }
    const answer = await lookAtLink(link, wasActive, asking.signal).catch((e: unknown) =>
      e instanceof TooManyCalls ? e : undefined,
    );
    if (isStopped) {
      return;
    }
    if (mine !== round) {
      // Whoever took its place says it instead.
      isActive ||= wasActive;
      return;
    }
    isTelling = false;
    if (answer === 'closed') {
      closed();
      return;
    }
    if (answer instanceof TooManyCalls) {
      // The server is there, and nothing says that the link is closed.
      isActive ||= wasActive;
      set({ unreachable: false, waiting: isActive });
      later(answer.wait);
      isPaused = true;
      return;
    }
    if (answer) {
      set({ unreachable: false, waiting: false });
      keepTime(answer, asked);
    } else {
      isActive ||= wasActive;
      set({ unreachable: true });
    }
    later();
  }

  /** After its time, only somebody who presses opens it again, also where it is remembered. */
  function closed() {
    if (left() < NEARLY) {
      go({ at: 'timed-out' });
    } else {
      // Something happened to the link, or somebody closed it in another window. The server says what
      // the link shows now, and opens nothing.
      void open(false);
    }
  }

  function tick() {
    if (!times) {
      return;
    }
    if (left() <= 0) {
      go({ at: 'timed-out' });
      return;
    }
    const isDue = since(times.asked) >= times.untilWarning;
    const warning = isDue ? Math.max(1, Math.ceil(left() / 60_000)) : undefined;
    if (warning !== view.warning) {
      set({ warning });
    }
  }

  function onDoing() {
    if (!isOpen()) {
      return;
    }
    isActive = true;
    if (isPaused && !view.waiting) {
      set({ waiting: true });
    }
    const wait = view.warning === undefined ? BETWEEN : BETWEEN_WARNED;
    if (!isTelling && !isPaused && since(toldAt) >= wait) {
      void ask();
    }
  }

  /** The clocks of a window that nobody sees can stand still. */
  function onLook() {
    if (document.visibilityState === 'visible') {
      tick();
      void ask();
    }
  }

  /** The Back button can bring a whole page back as it was. What was closed there stays closed. */
  function onShow(event: PageTransitionEvent) {
    const isClosed = ['timed-out', 'closed', 'left', 'not-left'].includes(view.place.at);
    if (event.persisted && !isClosed) {
      void open(!isOpen());
    }
  }

  /** Only the server knows whether it is closed. */
  async function leave() {
    if (view.busy || link === undefined) {
      return;
    }
    const mine = begin();
    set({ busy: true });
    const isClosed = await leaveLink(link).then(
      () => true,
      () => false,
    );
    if (mine !== round || isStopped) {
      return;
    }
    if (isClosed) {
      token = undefined;
      link = undefined;
      forgetLink();
    }
    go({ at: isClosed ? 'left' : 'not-left' });
  }

  return {
    now: () => view,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    /** React does this twice in development. The second time, only the ID is in the address. */
    start: () => {
      isStopped = false;
      const clock = setInterval(tick, 1000);
      window.addEventListener('hashchange', onAddress);
      window.addEventListener('pageshow', onShow);
      document.addEventListener('visibilitychange', onLook);
      DOING.forEach((one) => {
        window.addEventListener(one, onDoing, { passive: true });
      });
      if (view === START && round === 0) {
        onAddress();
      }
      return () => {
        isStopped = true;
        clearInterval(clock);
        clearTimeout(next);
        window.removeEventListener('hashchange', onAddress);
        window.removeEventListener('pageshow', onShow);
        document.removeEventListener('visibilitychange', onLook);
        DOING.forEach((one) => {
          window.removeEventListener(one, onDoing);
        });
      };
    },
    openAgain: () => {
      void open(true);
    },
    needMoreTime: onDoing,
    /** For a code that came before, or that a colleague asked for. */
    typeCode: () => {
      if (view.place.at === 'shown') {
        set({ place: { ...view.place, isTyping: true }, problem: undefined });
        later();
      }
    },
    askForCode: () => {
      const { place } = view;
      if (place.at !== 'shown') {
        return;
      }
      void send(
        'sending',
        (link, token) => sendLinkCode(link, token, place.link.codesSent),
        (shown, asked) => {
          show(shown, asked, shown.codeOpen);
          if (place.isTyping && shown.codeOpen) {
            set({ sent: shown.codeSent ? 'sentAgain' : 'already' });
          }
        },
      );
    },
    enter: (code: string, remember: boolean) => {
      void send(
        'code',
        async (link, token) => {
          const answer = await enterLinkCode(link, token, code, remember);
          // The cookie from before can have got too old. A browser that brings the new one keeps them.
          return answer.result === 'no-cookies'
            ? enterLinkCode(link, token, code, remember)
            : answer;
        },
        (shown, asked) => {
          show(shown, asked, false);
        },
      );
    },
    leave: () => {
      void leave();
    },
  };
}

export type LinkStore = ReturnType<typeof createLink>;
