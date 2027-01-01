import {
  giveDateOfBirth,
  leaveForm,
  lookAtForm,
  openEmailedForm,
  openForm,
  returnForm,
  sayWhoSigns,
  signForm,
  wasSigned,
  type FormDetails,
  type FormProblem,
  type OpenForm,
  type Signature,
  type SignerForm,
  type SigningDevice,
  type WhoSigns,
  type WrongSignature,
  type WrongSigner,
} from '../../api/forms';
import { TooManyCalls } from '../../api/calls';
import { DOING, moment, since, type Moment } from '../../shared/clock';
import { takeCode } from './code';

/** Why there is no form any more, or none yet. */
export type End =
  | 'bad-code'
  /** The browser says so itself, and the code still works. */
  | 'no-cookies'
  /** The first answer after the code knew nothing of it: it was closed, or no cookie was kept. */
  | 'not-kept'
  | 'signed'
  | 'returned'
  | 'locked'
  /** Nobody did anything for too long. */
  | 'timed-out'
  /** Staff showed another code, or the Request was closed. The server doesn't say which. An emailed
   * one can be open in another browser too. */
  | 'ended'
  /** The practice can't go on for now. */
  | 'stopped'
  /** "Sign" was pressed, and the server can't say here whether the form is signed. */
  | 'unknown';

/** The words of the form for whoever helps or signs, as it was typed for them. */
export interface Said {
  who: WhoSigns;
  says: SignerForm;
}

export type Place =
  /** No form, and nothing to say about one. */
  | { at: 'nowhere' }
  | { at: 'opening' }
  /** The server didn't answer, so the code is kept. */
  | { at: 'not-opened' }
  /** Its time is over by the clock of this device. Only the server knows whether it really is. */
  | { at: 'checking' }
  /** The form is closed, and only the server knows whether it was signed before. */
  | { at: 'settling' }
  | { at: 'date' }
  | { at: 'form'; details: FormDetails; said: Said | undefined }
  | { at: 'end'; why: End };

/** Unsure is when an answer was lost, so nobody knows whether it was signed. */
export type SignProblem = 'not-saved' | 'unsure' | 'too-often';

export interface Visit {
  place: Place;
  /** Where the last form that opened is signed. Its words stay right after it is closed. */
  device: SigningDevice;
  /** While something that was pressed is on its way. */
  busy: boolean;
  /** The server doesn't answer. */
  unreachable: boolean;
  /** Somebody is there, and the server can't be told yet, because this address calls too often. */
  waiting: boolean;
  /** Nobody may see the form until the server has said that it is still open. */
  covered: boolean;
  /** Once it is due. The last one can't be put off: the form was open for the longest time. */
  warning: { minutes: number; isLast: boolean } | undefined;
  /** Goes up each time that Staff changed what the form says. */
  changes: number;
  /** Why the date of birth or the answer wasn't accepted. */
  problem: 'wrong' | 'not-a-date' | 'not-sent' | undefined;
  /** What is wrong with whoever helps or signs. */
  wrongSigner: readonly WrongSigner[];
  /** Why it isn't signed, or not surely: all that is missing, or what went wrong. */
  notSigned: readonly WrongSignature[] | SignProblem | undefined;
}

/** It leaves the device as it is. */
const NOTHING: Omit<Visit, 'device'> = {
  place: { at: 'nowhere' },
  busy: false,
  unreachable: false,
  waiting: false,
  covered: false,
  warning: undefined,
  changes: 0,
  problem: undefined,
  wrongSigner: [],
  notSigned: undefined,
};
const START: Visit = { ...NOTHING, device: 'TABLET' };

const PAUSE = 5000;
/** So long the server can wait for the news that somebody is there. */
const BETWEEN = 15_000;
/** When the form warns already, but still not for every key. */
const BETWEEN_WARNED = 1000;
/** So long the details stay without an answer. Perhaps the form is closed already. */
const UNSURE = 15_000;
/** So close to the end by this device, the server had reached it. */
const NEARLY = 5000;

/** Nothing that somebody pressed or saw before counts any more. */
const NO_PROBLEM = { problem: undefined, wrongSigner: [], notSigned: undefined } as const;

/** The version also goes up for what isn't on the form, such as an appointment. */
const isSame = (one: FormDetails, other: FormDetails) =>
  one.basis === other.basis && !one.signsFor === !other.signsFor;

/**
 * One device and the forms that it opens, one after the other. The server decides when a form is
 * over. This only hides it earlier when it can't ask.
 *
 * Only one question is on its way at a time. A newer one takes its place, and its answer then counts
 * for nothing, however late it comes.
 */
export function createVisit() {
  let visit = START;
  const listeners = new Set<() => void>();
  function set(part: Partial<Visit>) {
    visit = { ...visit, ...part };
    listeners.forEach((listener) => {
      listener();
    });
  }

  let code: string | undefined;
  /** From an email. It opens nothing before somebody typed the date of birth. */
  let link: string | undefined;
  /** What this page had open before is closed first. */
  let leaving: Promise<void> = Promise.resolve();
  let form: string | undefined;
  let times:
    { asked: Moment; untilWarning: number; untilEnd: number; canStay: boolean } | undefined;
  /** What somebody has read last, also while it is covered or being checked. */
  let read: FormDetails | undefined;
  /** Only for what was read last. */
  let said: Said | undefined;
  let answeredAt = moment();
  /** So much longer the details can stay, because the server said when it can be asked again. */
  let patience = 0;
  /** Until then. */
  let isPaused = false;
  let hasSeenLast = false;
  /** Whether the server knew this browser again after the code, so that it keeps cookies. */
  let isKept = false;
  /** Its time is over by the clock of this device, and the server hasn't said anything since. */
  let isOver = false;
  let round = 0;
  let asking: AbortController | undefined;
  let next: ReturnType<typeof setTimeout> | undefined;
  let isActive = false;
  /** While the news that somebody is there is on its way. */
  let isTelling = false;
  let toldAt = moment();
  let isOpening = false;
  /** Whether "Sign" was pressed, so the form can be closed because it is signed. */
  let hasPressed = false;
  /** Whether an answer to that was lost. A later one says nothing about it. */
  let isUnsure = false;

  /** From now on, the answers to everything before count for nothing. */
  function begin(): number {
    clearTimeout(next);
    asking?.abort();
    isTelling = false;
    isPaused = false;
    return ++round;
  }

  /** Nothing stays of the form before. */
  function forget() {
    begin();
    form = undefined;
    times = undefined;
    read = undefined;
    said = undefined;
    isActive = false;
    hasSeenLast = false;
    isKept = false;
    isOver = false;
    hasPressed = false;
    isUnsure = false;
  }

  const left = () => (times ? times.untilEnd - since(times.asked) : Infinity);

  function end(why: End) {
    forget();
    set({ ...NOTHING, place: { at: 'end', why } });
  }

  function closed(isUnknown: boolean) {
    const isLate = isOver || left() < NEARLY;
    void settle(isLate ? 'timed-out' : isUnknown && !isKept ? 'not-kept' : 'ended');
  }

  /**
   * Whoever pressed "Sign" hears that the form is signed, also when that answer was lost. When the
   * server doesn't say yes, nobody knows: this browser may have another form open by now.
   *
   * @param why when "Sign" was never pressed
   */
  async function settle(why: End) {
    const was = form;
    if (!hasPressed || was === undefined) {
      end(why);
      return;
    }
    forget();
    set({ ...NOTHING, place: { at: 'settling' } });
    const mine = round;
    while (mine === round) {
      try {
        // Afterwards, nothing that is still on its way can sign it.
        await leaveForm(was);
        const isSigned = await wasSigned(was);
        if (mine === round) {
          end(isSigned ? 'signed' : 'unknown');
        }
      } catch {
        if (mine === round) {
          set({ unreachable: true });
          await new Promise((resolve) => setTimeout(resolve, PAUSE));
        }
      }
    }
  }

  function stopped() {
    const was = form;
    const isLeaving = hasPressed;
    void settle('stopped');
    if (!isLeaving) {
      // It would otherwise be there again as soon as the practice can go on, whoever holds the device.
      void leaveForm(was).catch(() => undefined);
    }
  }

  function show(now: OpenForm, asked: Moment) {
    times = {
      asked,
      untilWarning: now.secondsUntilWarning * 1000,
      untilEnd: now.secondsLeft * 1000,
      canStay: now.canStay,
    };
    answeredAt = moment();
    patience = 0;
    isOver = false;
    const { changes } = visit;
    const isOther = read !== undefined && (!now.details || !isSame(read, now.details));
    read = now.details;
    if (isOther) {
      said = undefined;
    }
    set({
      place: read ? { at: 'form', details: read, said } : { at: 'date' },
      unreachable: false,
      waiting: false,
      covered: document.visibilityState === 'hidden',
      changes: isOther ? changes + 1 : changes,
      ...(isOther && NO_PROBLEM),
    });
    tick();
  }

  /** Whoever read something else reads it again, also when the page had shown it before. */
  function showAgain(now: OpenForm, asked: Moment) {
    const { changes } = visit;
    said = undefined;
    show(now, asked);
    set({ changes: changes + 1 });
  }

  function later(time = PAUSE) {
    clearTimeout(next);
    next = setTimeout(() => void ask(), time);
  }

  async function ask() {
    if (form === undefined || visit.busy) {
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
    const answer = await lookAtForm(form, wasActive, asking.signal).catch((e: unknown) =>
      e instanceof TooManyCalls ? e : undefined,
    );
    if (mine !== round) {
      // Whoever took its place says it instead.
      isActive ||= wasActive;
      return;
    }
    isTelling = false;
    if (answer instanceof TooManyCalls) {
      // The server is there, and nothing says that the form is closed. It stays, but not for ever.
      isActive ||= wasActive;
      patience ||= answer.wait;
      set({ unreachable: false, waiting: isActive });
      later(answer.wait);
      isPaused = true;
    } else if (answer?.result === 'closed') {
      closed(answer.isUnknown);
    } else if (answer?.result === 'stopped') {
      stopped();
    } else {
      if (answer) {
        isKept = true;
        show(answer, asked);
      } else {
        isActive ||= wasActive;
        set({ unreachable: true });
      }
      later();
    }
  }

  /** What somebody pressed. Until its answer comes, nothing else is asked. */
  async function send<T>(
    work: (form: string) => Promise<T>,
    then: (answer: T, asked: Moment) => void,
    lost: Partial<Visit> = { problem: 'not-sent' },
  ) {
    if (form === undefined || visit.busy) {
      return;
    }
    const mine = begin();
    // This says it too.
    isActive = false;
    set({ busy: true, ...NO_PROBLEM });
    const asked = moment();
    const answer = await work(form).catch(() => undefined);
    if (mine !== round) {
      return;
    }
    set({ busy: false });
    if (answer === undefined) {
      // Perhaps the server doesn't know that somebody is there.
      isActive = true;
      set(lost);
    } else {
      then(answer, asked);
    }
    // Not when that was the end.
    if (mine === round) {
      // Whoever still holds the device doesn't wait to see what was said.
      later(visit.covered ? 0 : PAUSE);
    }
  }

  /**
   * One code after the other, because the last answer decides what this browser has open. Only the
   * newest code counts.
   */
  async function open() {
    if (code === undefined) {
      return;
    }
    // Some browsers block them without saying so. Those hear of it after the first answer.
    if (!navigator.cookieEnabled) {
      code = undefined;
      end('no-cookies');
      return;
    }
    forget();
    set({ ...NOTHING, place: { at: 'opening' } });
    if (isOpening) {
      return;
    }
    isOpening = true;
    while (isOpening) {
      isOpening = await openNewest();
    }
  }

  const hasCode = () => code !== undefined;

  /** False when there is nothing more to open. */
  async function openNewest(): Promise<boolean> {
    if (code === undefined) {
      return false;
    }
    const mine = round;
    const asked = moment();
    const answer = await openForm(code).catch(() => undefined);
    if (mine !== round) {
      // Nobody wants it any more. With another code, the server closes it by itself.
      if (!hasCode() && answer?.result === 'opened') {
        void leaveForm(answer.form).catch(() => undefined);
      }
      return true;
    }
    if (answer === undefined) {
      set({ place: { at: 'not-opened' } });
      return false;
    }
    code = undefined;
    if (answer.result === 'refused') {
      end('bad-code');
      return false;
    }
    form = answer.form;
    set({ device: answer.device });
    isActive = false;
    toldAt = asked;
    show(answer.now, asked);
    later();
    return false;
  }

  /** The date comes first, so nothing is sent yet. The address can have changed only this page. */
  function askForDate() {
    const was = form;
    if (was !== undefined) {
      leaving = leaveForm(was).catch(() => undefined);
    }
    code = undefined;
    if (!navigator.cookieEnabled) {
      link = undefined;
      end('no-cookies');
      set({ device: 'EMAIL' });
      return;
    }
    forget();
    set({ ...NOTHING, device: 'EMAIL', place: { at: 'date' } });
  }

  /** The link stays until it opened the form, so that a lost answer can be asked for again. */
  async function openEmailed(token: string, typed: string) {
    if (visit.busy) {
      return;
    }
    const mine = begin();
    set({ busy: true, ...NO_PROBLEM });
    await leaving;
    const asked = moment();
    const answer = await openEmailedForm(token, typed).catch(() => undefined);
    if (mine !== round) {
      // Nobody wants it any more.
      if (answer?.result === 'opened') {
        void leaveForm(answer.form).catch(() => undefined);
      }
      return;
    }
    set({ busy: false });
    switch (answer?.result) {
      case undefined:
        set({ problem: 'not-sent' });
        break;
      case 'wrong':
      case 'not-a-date':
        set({ problem: answer.result });
        break;
      case 'opened':
        link = undefined;
        form = answer.form;
        set({ device: answer.device });
        isActive = false;
        toldAt = asked;
        show(answer.now, asked);
        later();
        break;
      case 'refused':
        link = undefined;
        end('bad-code');
        break;
      case 'locked':
      case 'stopped':
        link = undefined;
        end(answer.result);
    }
  }

  /** A page without a code is one that somebody came back to, or loaded again. */
  function goNowhere() {
    const was = form;
    // Then nothing is open because of this page, and what is open belongs to another one.
    const onlyAsked = was === undefined && link !== undefined && visit.problem !== 'not-sent';
    forget();
    code = undefined;
    link = undefined;
    set(NOTHING);
    if (!onlyAsked) {
      void leaveForm(was).catch(() => undefined);
    }
  }

  /** The camera opens a new page, but a pasted address can also change only this one. */
  function onAddress() {
    const taken = takeCode();
    if (taken === undefined) {
      return;
    }
    if ('link' in taken) {
      ({ link } = taken);
      askForDate();
    } else {
      ({ code } = taken);
      link = undefined;
      void open();
    }
  }

  function tick() {
    if (!times || form === undefined) {
      return;
    }
    if (left() <= 0) {
      times = undefined;
      isOver = true;
      if (visit.busy) {
        // What was pressed can have given more time, so nothing is thrown away. Its answer comes
        // first, and then the next question.
        set({ covered: true, warning: undefined });
        return;
      }
      set({ place: { at: 'checking' }, warning: undefined });
      void ask();
      return;
    }
    if (visit.place.at === 'form' && !visit.covered && since(answeredAt) > UNSURE + patience) {
      set({ covered: true });
    }
    const isLast = !times.canStay;
    const isDue = since(times.asked) >= times.untilWarning && !(isLast && hasSeenLast);
    const minutes = isDue ? Math.max(1, Math.ceil(left() / 60_000)) : undefined;
    const warning = minutes === undefined ? undefined : { minutes, isLast };
    if (warning?.minutes !== visit.warning?.minutes || warning?.isLast !== visit.warning?.isLast) {
      set({ warning });
    }
  }

  function onDoing() {
    if (form === undefined || isOver) {
      return;
    }
    isActive = true;
    if (isPaused && !visit.waiting) {
      set({ waiting: true });
    }
    // The next question says it, unless that is too late.
    const wait = visit.warning?.isLast === false ? BETWEEN_WARNED : BETWEEN;
    if (!isTelling && !isPaused && since(toldAt) >= wait) {
      void ask();
    }
  }

  /** Whoever comes back to the page, or wakes the device up, can be somebody else. */
  function onLook() {
    if (form === undefined) {
      return;
    }
    set({ covered: true });
    if (document.visibilityState === 'visible') {
      void ask();
    }
  }

  /** The Back button can bring a whole page back as it was. */
  function onShow(event: PageTransitionEvent) {
    if (event.persisted) {
      goNowhere();
    }
  }

  return {
    now: () => visit,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    /** React does this twice in development, but a code works only once. */
    start: () => {
      const clock = setInterval(tick, 1000);
      window.addEventListener('hashchange', onAddress);
      window.addEventListener('pageshow', onShow);
      document.addEventListener('visibilitychange', onLook);
      DOING.forEach((one) => {
        window.addEventListener(one, onDoing, { passive: true });
      });
      onAddress();
      if (visit === START) {
        goNowhere();
      }
      return () => {
        clearInterval(clock);
        window.removeEventListener('hashchange', onAddress);
        window.removeEventListener('pageshow', onShow);
        document.removeEventListener('visibilitychange', onLook);
        DOING.forEach((one) => {
          window.removeEventListener(one, onDoing);
        });
      };
    },
    openAgain: () => {
      void open();
    },
    needMoreTime: onDoing,
    /** Read, but it can't be put off. */
    goOn: () => {
      hasSeenLast = true;
      tick();
    },
    /** Whoever goes to another screen has read it. */
    forgetProblem: () => {
      set(NO_PROBLEM);
    },
    giveDate: (typed: string) => {
      if (link !== undefined) {
        void openEmailed(link, typed);
        return;
      }
      void send(
        (form) => giveDateOfBirth(form, typed),
        (answer, asked) => {
          isKept ||= answer.result !== 'closed';
          switch (answer.result) {
            case 'open':
              toldAt = asked;
              show(answer, asked);
              break;
            case 'not-a-date':
              // Somebody is there, but the server counted nothing.
              isActive = true;
              set({ problem: answer.result });
              break;
            case 'wrong':
              set({ problem: answer.result });
              break;
            case 'locked':
              end('locked');
              break;
            case 'closed':
              closed(answer.isUnknown);
              break;
            case 'stopped':
              stopped();
          }
        },
      );
    },
    /** The server puts it into the words of the form, which are then read before anybody signs. */
    sayWho: (who: WhoSigns) => {
      void send(
        async (form) => {
          const answer = await sayWhoSigns(form, who);
          // With other details than the page has shown. Those come first.
          const isOther =
            answer.result === 'changed' ||
            (answer.result === 'open' && !(read && answer.details && isSame(read, answer.details)));
          return isOther
            ? {
                result: 'changed' as const,
                now: await lookAtForm(form, true, new AbortController().signal),
              }
            : answer;
        },
        (answer, asked) => {
          const now = answer.result === 'changed' ? answer.now : answer;
          switch (now.result) {
            case 'open':
              toldAt = asked;
              if (now === answer && now.details?.says) {
                said = { who, says: now.details.says };
                // What the form says without them stays as it was.
                show({ ...now, details: { ...now.details, says: read?.says } }, asked);
              } else {
                showAgain(now, asked);
              }
              break;
            case 'wrong':
              set({ wrongSigner: now.wrong });
              break;
            case 'closed':
              closed(now.isUnknown);
              break;
            case 'stopped':
              stopped();
          }
        },
      );
    },
    /** Whoever signs is somebody else after all, or was typed wrongly. */
    changeWho: () => {
      said = undefined;
      if (visit.place.at === 'form') {
        set({ ...NO_PROBLEM, place: { ...visit.place, said } });
      }
    },
    /**
     * Closes the form unsigned.
     *
     * @param seen what somebody read before they said so. The page can know something newer
     */
    giveBack: (seen: FormDetails, problem: FormProblem) => {
      void send(
        async (form) => {
          const answer = await returnForm(form, seen.version, problem);
          if (answer.result !== 'changed') {
            return answer;
          }
          const now = await lookAtForm(form, true, new AbortController().signal);
          // Only something that isn't on the form changed, so what was pressed still counts.
          return now.result === 'open' && now.details && isSame(now.details, seen)
            ? returnForm(form, now.details.version, problem)
            : now;
        },
        (answer, asked) => {
          switch (answer.result) {
            case 'open':
              showAgain(answer, asked);
              break;
            case 'changed':
              // The next question shows it.
              isActive = true;
              set({ problem: 'not-sent' });
              break;
            case 'returned':
              end('returned');
              break;
            case 'closed':
              closed(answer.isUnknown);
              break;
            case 'stopped':
              stopped();
          }
        },
      );
    },
    /**
     * Pressed again after an answer was lost, it still signs only once.
     *
     * @param seen what somebody read before they signed
     * @param who it says that helps or signs, when it isn't the Patient alone
     */
    sign: (seen: SignerForm, who: WhoSigns | undefined, signature: Signature) => {
      void send(
        async (form) => {
          hasPressed = true;
          const mine = round;
          const wasUnsure = isUnsure;
          isUnsure = true;
          const answer = await signForm(form, seen.fingerprint, who, signature);
          // The next form has its own.
          if (mine === round) {
            isUnsure = wasUnsure;
          }
          return answer.result === 'changed'
            ? lookAtForm(form, true, new AbortController().signal).catch(() => answer)
            : answer;
        },
        (answer, asked) => {
          switch (answer.result) {
            case 'signed':
              end('signed');
              break;
            case 'open':
              showAgain(answer, asked);
              break;
            case 'changed':
              isActive = true;
              set({ notSigned: isUnsure ? 'unsure' : 'not-saved' });
              break;
            case 'wrong':
              set({ notSigned: answer.wrong });
              break;
            case 'not-saved':
              set({ notSigned: isUnsure ? 'unsure' : answer.result });
              break;
            case 'too-often':
              set({ notSigned: answer.result });
              break;
            case 'closed':
              closed(answer.isUnknown);
              break;
            case 'stopped':
              stopped();
          }
        },
        { notSigned: 'unsure' },
      );
    },
  };
}

export type VisitStore = ReturnType<typeof createVisit>;
