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
import {
  answerRequest,
  wasAnswered,
  type Answer,
  type AnswerKind,
  type AnswerResult,
} from '../../api/answers';
import { TooManyCalls } from '../../api/calls';
import { wereFilesReleased, type Released } from '../../api/releases';
import { chooseReminder, type ChosenReminder, type WrongReminderDay } from '../../api/reminders';
import {
  downloadSignedForm,
  openPaperForm,
  seeSentRequest,
  type SentRequest,
} from '../../api/sentRequest';
import { DOING, moment, since, type Moment } from '../../shared/clock';
import { saveFile } from '../../shared/saveFile';
import { missingOf, receivedOf, recordOf, type Missing, type SentRecord } from './upload/record';
import { createUploads, type UploadStore } from './upload/uploads';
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
  /** With an answer that ended the link. Nothing here says whom it is about. */
  | { at: 'answered'; kind: AnswerKind; practice: SentRequest['practice'] }
  /**
   * The practice has what was sent, and that ended the link.
   *
   * @param missing with a name only where the page knows it
   * @param sent what only the page knows that sent it. It goes when the time of the visit is over,
   *     and when the page is left or loaded again
   */
  | {
      at: 'received';
      practice: SentRequest['practice'];
      missing: Missing[];
      /** How a link for missing files ended. Only the server knows it. */
      ending: Released['ending'];
      /** How many files came the last time. */
      added: number;
      sent?: {
        record: SentRecord | undefined;
        invitation: { link: string; address: string } | undefined;
      };
    }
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
  /** What was sent, with the Patient. Only while the link is open, and never kept anywhere else. */
  request: SentRequest | 'loading' | RequestFailure;
  /** What became of asking for the form once more, while everything else stays on the page. */
  formAgain: 'coming' | RequestFailure | undefined;
  copy: Copy | undefined;
  /** The picture of a form on paper that somebody here opened. Only ever in memory, as above. */
  picture: Blob | undefined;
  /** The files that somebody sends. Only while the link is open and files can be sent on the page. */
  uploads: UploadStore | undefined;
  /** What became of answering. Each one is new, also with the same reason. */
  answered: Answered | undefined;
  /** What became of choosing the day of a reminder. Each one is new, as above. */
  reminded: Reminded | undefined;
  /**
   * Who has an answer that was kept although nothing is open here any more. Whatever is shown then
   * says so, and nothing about the Patient.
   */
  kept: SentRequest['practice'] | undefined;
  /**
   * How many files were missing when this window had the link open only for adding them. Nobody else
   * hears that it was, because it says that something arrived. Otherwise 0.
   */
  wasMissing: number;
}
/** The first four are news on the page of the Request, and the rest in the question. */
export interface Answered {
  is: 'saved' | 'already' | 'already-same' | 'changed' | 'too-long' | 'not-sent' | 'too-busy';
}
/** The first two are news on the page of the Request, and the rest beside the day. */
export type Reminded =
  | { is: 'saved' | 'changed' | 'not-sent' | 'too-busy' }
  | { is: 'wrong'; day: WrongReminderDay }
  | { is: 'limit'; nextAt: string };
export type RequestFailure = 'failed' | 'too-busy';
/** What became of downloading the form. Each one is new, also with the same reason. */
export type Copy =
  | { is: 'coming' }
  /** The browser has it, and can still ask the visitor about it or refuse it. */
  | { is: 'given' }
  | { is: 'limit'; nextAt: string }
  | { is: 'too-busy' }
  | { is: 'not-saved' };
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
  request: 'loading',
  formAgain: undefined,
  copy: undefined,
  picture: undefined,
  uploads: undefined,
  answered: undefined,
  reminded: undefined,
  kept: undefined,
  wasMissing: 0,
};

const canBeOpened = ({ state, visit }: ShownLink) => state === 'WORKS' && !visit;

/** After these, nobody can send files with this link any more. The server ends it. */
const ENDS_LINK: readonly AnswerKind[] = ['NOT_A_PATIENT', 'CANNOT_SEND'];

/** The same Request, with what counts now and what can be answered now. An answer ends the wait for a reminder. */
function answeredWith(
  request: SentRequest,
  counts: AnswerKind | undefined,
  answers: AnswerKind[],
): SentRequest {
  const now = { ...request, answers };
  delete now.answer;
  delete now.reminder;
  return counts ? { ...now, answer: counts } : now;
}

/** The same Request, with the day that counts now, or where none can be chosen any more. */
function remindedWith(request: SentRequest, reminder: ChosenReminder | undefined): SentRequest {
  const now = { ...request };
  delete now.reminder;
  return reminder ? { ...now, reminder } : now;
}

/** What the page draws. So that a browser takes it for nothing else. */
const PICTURES: Partial<Record<string, string>> = { PNG: 'image/png', JPG: 'image/jpeg' };

const PAUSE = 15_000;
/** Between two questions about the same that nobody answers. */
const LONGEST_PAUSE = 5 * 60_000;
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
  /** The same for what was sent, which can take longer than the next question about the time. */
  let reading = 0;
  /** How often somebody answered or chose a day. What was asked before that doesn't know it. */
  let answering = 0;
  /**
   * Whether the server said that the link is closed when it was asked for the Request, while it says
   * that it is open when it is asked for the link. Once more, and the page would ask for ever.
   */
  let wasRefused = false;
  /** The link that was open here only for adding what is missing, and how many files that was. */
  let forMissing: { link: string; files: number } | undefined;
  /** The link that was open here for everything. */
  let forAll: string | undefined;
  /** Gives back the file that the browser got last. */
  let giveBack: (() => void) | undefined;
  /** How often somebody wanted a link open. What the page asks by itself doesn't count. */
  let wanted = 0;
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

  /** Whatever is shown next, nothing about the Patient stays. */
  function go(place: LinkPlace) {
    begin();
    dropRequest();
    times = undefined;
    isActive = false;
    set({ ...START, place, kept: view.kept });
  }

  /** Whatever is on its way or was given to the browser. */
  function dropRequest() {
    reading++;
    giveBack?.();
    giveBack = undefined;
    stopUploads();
  }

  /** Whatever is on its way ends, and no name of a file stays. */
  function stopUploads() {
    view.uploads?.stop();
    set({ uploads: undefined });
  }

  /** The same ones go on when only the page of the Request was read again. */
  function startUploads(of: string, isOn: boolean) {
    if (!isOn) {
      stopUploads();
    } else if (!view.uploads) {
      // What arrived since this window had it open for everything must be said here first.
      const hasArrived = isForMissingFile() && forAll === of;
      forAll = isForMissingFile() ? undefined : of;
      set({
        uploads: createUploads(
          of,
          {
            // A long upload is somebody who is there.
            onProgress: onDoing,
            onClosed: closed,
            onSent: () => {
              const { request } = view;
              if (typeof request !== 'string') {
                // There is nothing to answer any more.
                answering++;
                set({
                  request: answeredWith(request, undefined, []),
                  ...{ answered: undefined, reminded: undefined },
                });
              }
            },
            onReturned: () => {
              if (typeof view.request !== 'string') {
                void readAnswers(of);
              }
            },
            onAdding: (missing) => {
              addMissing(of, missing);
            },
          },
          hasArrived,
        ),
      });
    }
  }

  const isForMissingFile = () =>
    view.place.at === 'shown' && view.place.link.state === 'FOR_MISSING_FILE';

  /**
   * The practice has the rest, and the link that is open goes on only for the missing file. Nothing
   * of the Request can be seen with it any more.
   */
  function addMissing(of: string, files: number) {
    const { place } = view;
    forMissing = { link: of, files };
    forAll = undefined;
    if (place.at !== 'shown' || isForMissingFile()) {
      return;
    }
    reading++;
    set({
      place: { ...place, link: { ...place.link, state: 'FOR_MISSING_FILE' } },
      ...{ request: 'loading', formAgain: undefined, copy: undefined },
      // A form on paper names the Patient, and its picture must not stay.
      picture: undefined,
      ...{ answered: undefined, reminded: undefined },
    });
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
    set({ wasMissing: forMissing?.link === link ? forMissing.files : 0 });
    keepLink(shown.link);
    if (shown.visit) {
      set({ kept: undefined });
      toldAt = asked;
      keepTime(shown.visit, asked);
    }
    later();
    void read();
  }

  /**
   * What was sent, while the link is open.
   *
   * @param isForForm whether only the form is missing. Then the rest stays until there is an answer,
   *     and also when there is none
   */
  async function read(isForForm = false) {
    if (!isOpen() || view.busy || link === undefined) {
      return;
    }
    if (isForMissingFile()) {
      // Its page has everything from the list of the files.
      startUploads(link, true);
      return;
    }
    const mine = ++reading;
    const before = answering;
    set(
      isForForm
        ? { formAgain: 'coming' }
        : {
            request: 'loading',
            formAgain: undefined,
            copy: undefined,
            picture: undefined,
            answered: undefined,
            reminded: undefined,
          },
    );
    const answer = await seeSentRequest(link).catch((e: unknown) =>
      e instanceof TooManyCalls ? ('too-busy' as const) : ('failed' as const),
    );
    if (mine !== reading || isStopped) {
      return;
    }
    if (before !== answering) {
      // Somebody answered meanwhile. That says what can be answered now, and whether it is closed.
      const { request } = view;
      if (typeof request !== 'string') {
        set(
          typeof answer === 'string'
            ? { formAgain: 'failed' }
            : {
                request: remindedWith(
                  answeredWith(answer, request.answer, request.answers),
                  request.reminder,
                ),
                formAgain: answer.form ? undefined : 'failed',
              },
        );
      }
      return;
    }
    if (answer === 'closed') {
      if (wasRefused) {
        set({ request: 'failed', formAgain: undefined });
      } else {
        wasRefused = true;
        closed();
      }
    } else if (typeof answer === 'string') {
      set(isForForm ? { formAgain: answer } : { request: answer });
    } else {
      wasRefused = false;
      startUploads(link, answer.uploads);
      set({ request: answer, formAgain: isForForm && !answer.form ? 'failed' : undefined });
    }
  }

  /**
   * What can be answered again. Everything else stays on the page. Until somebody says it, it asks
   * again after a while, and each time later.
   */
  async function readAnswers(of: string, wait = PAUSE) {
    const mine = reading;
    const before = answering;
    const isWanted = () =>
      mine === reading && before === answering && !isStopped && typeof view.request !== 'string';
    const answer = await seeSentRequest(of).catch(() => undefined);
    const { request } = view;
    if (!isWanted() || typeof request === 'string') {
      return;
    }
    if (typeof answer === 'object') {
      set({ request: answeredWith(request, answer.answer, answer.answers) });
    } else if (answer === undefined) {
      setTimeout(() => {
        if (isWanted()) {
          void readAnswers(of, Math.min(wait * 2, LONGEST_PAUSE));
        }
      }, wait);
    }
  }

  /** The server has recorded it when the file arrives. */
  async function download() {
    const { request, copy } = view;
    if (typeof request === 'string' || view.busy || link === undefined || copy?.is === 'coming') {
      return;
    }
    const mine = reading;
    const before = answering;
    giveBack?.();
    giveBack = undefined;
    set({ copy: { is: 'coming' } });
    const { paper } = request;
    const answer = await (paper ? openPaperForm : downloadSignedForm)(link).catch((e: unknown) => ({
      result: e instanceof TooManyCalls ? ('too-busy' as const) : ('not-saved' as const),
    }));
    // Whoever closed it meanwhile doesn't want it any more.
    if (mine !== reading || isStopped) {
      return;
    }
    switch (answer.result) {
      case 'done':
        if (paper && PICTURES[paper.kind]) {
          const picture = new Blob([answer.content], { type: PICTURES[paper.kind] ?? '' });
          set({ copy: undefined, picture });
        } else {
          const name = paper
            ? `${request.reference}-form.pdf`
            : `signed-form-${request.reference}.pdf`;
          giveBack = saveFile(answer.content, name);
          set({ copy: { is: 'given' } });
        }
        break;
      case 'closed':
      case 'changed':
        if (before !== answering) {
          // Somebody answered meanwhile, and that says whether it is closed.
          set({ copy: { is: 'not-saved' } });
        } else if (answer.result === 'closed') {
          closed();
        } else {
          void read();
        }
        break;
      case 'limit':
        set({ copy: { is: 'limit', nextAt: answer.nextAt } });
        break;
      default:
        set({ copy: { is: answer.result } });
    }
  }

  /**
   * Asks the server what the link is good for. Nothing is sent by email.
   *
   * @param reopens whether somebody wants that. Otherwise the page asks by itself about a link that
   *     was open, and a browser that is remembered doesn't open it again
   */
  async function open(reopens: boolean) {
    if (reopens) {
      wanted++;
      wasRefused = false;
      set({ kept: undefined });
    }
    if (!navigator.cookieEnabled) {
      go({ at: 'no-cookies' });
      return;
    }
    go({ at: 'opening' });
    const mine = round;
    // Somebody asked again meanwhile, or the page is gone. Asked anew after every answer.
    const isOver = () => mine !== round || isStopped;
    const asked = moment();
    const hasToken = token !== undefined;
    const work =
      token !== undefined
        ? openLink(token, reopens)
        : link !== undefined
          ? resumeLink(link, reopens)
          : undefined;
    const answer = work ? await work.catch(() => undefined) : ({ result: 'refused' } as const);
    if (isOver()) {
      return;
    }
    if (answer?.result === 'shown' && answer.link.state === 'ENDED' && answer.link.practice) {
      // Perhaps because the practice has the files. Only a browser that had it open hears that.
      const news = await wereFilesReleased(answer.link.link).catch(() => undefined);
      if (isOver()) {
        return;
      }
      if (!news?.released) {
        if (news) {
          show(answer.link, asked, false);
        } else {
          go({ at: 'not-opened' });
        }
        return;
      }
      link = answer.link.link;
      keepLink(link);
      go({
        at: 'received',
        practice: answer.link.practice,
        missing: missingOf(news.leftOut, []),
        ending: news.ending,
        added: news.files.length,
      });
      return;
    }
    if (answer?.result === 'shown') {
      if (!reopens && canBeOpened(answer.link)) {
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
    if (canBeOpened(shown) && shown.codeOpen) {
      set({ place: { ...place, link: shown } });
      later();
      return;
    }
    show(shown, asked, false);
    if (canBeOpened(shown)) {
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
      return;
    }
    const { request, uploads, place } = view;
    const known = uploads?.now().known;
    const practice =
      typeof request !== 'string'
        ? request.practice
        : isForMissingFile() && place.at === 'shown'
          ? place.link.practice
          : undefined;
    const patient =
      typeof request !== 'string'
        ? request.patient?.name
        : typeof known === 'object' && known.adding
          ? (known.adding.patientName ?? '')
          : undefined;
    const record = uploads && recordOf(uploads.now(), patient);
    if (record && link !== undefined && practice) {
      void askAfter(link, record, practice);
    } else {
      whyClosed();
    }
  }

  /**
   * Something happened to the link, or somebody closed it in another window. The server says what
   * the link shows now, and opens nothing.
   */
  const whyClosed = () => void open(false);

  /**
   * Files were sent, and now the link is closed. That is so once the practice has them, and then
   * this page says it. Until the server answers, it stays as it is, and asks again each time later.
   */
  async function askAfter(
    of: string,
    record: SentRecord,
    practice: SentRequest['practice'],
    pause = PAUSE,
  ) {
    const mine = begin();
    const before = reading;
    const answer = await wereFilesReleased(of).catch((e: unknown) =>
      e instanceof TooManyCalls ? e.wait : undefined,
    );
    // Whoever left the page or closed it meanwhile wants to see no names any more.
    if (mine !== round || before !== reading || isStopped) {
      return;
    }
    if (typeof answer === 'object') {
      if (answer.released) {
        received(of, record, practice, answer);
      } else {
        whyClosed();
      }
      return;
    }
    set({ unreachable: answer === undefined });
    next = setTimeout(
      () => void askAfter(of, record, practice, Math.min(pause * 2, LONGEST_PAUSE)),
      answer ?? pause,
    );
  }

  function received(
    of: string,
    record: SentRecord,
    practice: SentRequest['practice'],
    released: Released,
  ) {
    const { address } = released;
    const sent = receivedOf(record, released);
    const until = times;
    go({
      at: 'received',
      practice,
      missing: missingOf(released.leftOut, sent ? sent.leftOut : []),
      ending: released.ending,
      added: released.files.length,
      sent: {
        record: sent,
        invitation: address ? { link: of, address } : undefined,
      },
    });
    // The names stay no longer than on every other page, also when nobody is there.
    times = until;
  }

  /** That the practice has the files stays on the page, without a name or the address. */
  function forgetReceived() {
    const { place } = view;
    if (place.at === 'received') {
      const missing = missingOf(
        place.missing.map(({ why }) => why),
        [],
      );
      times = undefined;
      const { practice, ending, added } = place;
      set({ place: { at: 'received', practice, missing, ending, added } });
    }
  }

  function tick() {
    if (!times) {
      return;
    }
    if (view.place.at === 'received') {
      if (left() <= 0) {
        forgetReceived();
      }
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

  /**
   * The browser can keep the whole page for the Back button. Then it would show the Patient for a
   * moment, before anything here runs again.
   */
  function onHide() {
    dropRequest();
    forgetReceived();
    set({
      request: 'loading',
      formAgain: undefined,
      copy: undefined,
      answered: undefined,
      reminded: undefined,
    });
  }

  /** The Back button can bring a whole page back as it was. What was closed there stays closed. */
  function onShow(event: PageTransitionEvent) {
    const isClosed = ['timed-out', 'closed', 'left', 'not-left', 'answered', 'received'].includes(
      view.place.at,
    );
    if (event.persisted && !isClosed) {
      void open(!isOpen());
    }
  }

  /**
   * What the visitor says instead of sending the Record. The same answer can be sent again after one
   * that was lost, and never counts twice.
   */
  async function answer(given: Answer) {
    if (view.busy || !isOpen() || link === undefined || typeof view.request === 'string') {
      return;
    }
    const { practice } = view.request;
    const asked = link;
    const mine = begin();
    answering++;
    set({ busy: true, answered: undefined, reminded: undefined });
    const ends = ENDS_LINK.includes(given.kind);
    let said: AnswerResult | { result: 'too-busy' | 'not-sent' | 'kept' } = await answerRequest(
      asked,
      given,
    ).catch((e: unknown) => ({
      result: e instanceof TooManyCalls ? ('too-busy' as const) : ('not-sent' as const),
    }));
    if (said.result === 'closed' || (said.result === 'not-sent' && (ends || mine !== round))) {
      // It can have been kept all the same, although nothing is open any more that could say it.
      const did = await wasAnswered(asked, given.press).catch(() => undefined);
      if (did === undefined) {
        said = { result: 'not-sent' };
      } else if (did) {
        said = { result: 'kept' };
      }
    }
    // Its time can be over meanwhile. Whoever answered wants to know all the same that it counts.
    const isStillHere = mine === round || (view.place.at === 'timed-out' && link === asked);
    if (isStopped || !isStillHere) {
      return;
    }
    const isKept = said.result === 'done' || said.result === 'kept';
    if (isKept && ends) {
      token = undefined;
      link = undefined;
      forgetLink();
      go({ at: 'answered', kind: given.kind, practice });
      return;
    }
    if (mine !== round) {
      if (isKept) {
        set({ kept: practice });
      }
      return;
    }
    set({ busy: false });
    if (said.result === 'closed' || said.result === 'kept') {
      if (isKept) {
        set({ kept: practice });
      }
      closed();
      return;
    }
    // As it is now. The browser can have put the page away meanwhile, and then nothing comes back.
    const { request } = view;
    if (typeof request !== 'string') {
      switch (said.result) {
        case 'done': {
          set({
            request: answeredWith(request, said.answer, said.answers),
            answered: { is: 'saved' },
          });
          break;
        }
        case 'already':
          set({
            request: answeredWith(request, said.kind, []),
            answered: { is: said.kind === given.kind ? 'already-same' : 'already' },
          });
          break;
        case 'changed':
          set({ request: { ...request, answers: [] }, answered: { is: 'changed' } });
          break;
        default:
          set({ answered: { is: said.result } });
      }
      // The files can have been sent meanwhile, or somebody ended the Request.
      view.uploads?.look();
    }
    later();
  }

  /** One email leaves on the day that the visitor chooses. The status of the Request stays. */
  async function remindMe(day: string) {
    if (view.busy || !isOpen() || link === undefined || typeof view.request === 'string') {
      return;
    }
    const mine = begin();
    answering++;
    set({ busy: true, answered: undefined, reminded: undefined });
    const said = await chooseReminder(link, day).catch((e: unknown) => ({
      result: e instanceof TooManyCalls ? ('too-busy' as const) : ('not-sent' as const),
    }));
    if (mine !== round || isStopped) {
      return;
    }
    set({ busy: false });
    if (said.result === 'closed') {
      closed();
      return;
    }
    // As it is now, as for an answer.
    const { request } = view;
    if (typeof request !== 'string') {
      switch (said.result) {
        case 'done':
          set({ request: remindedWith(request, said.reminder), reminded: { is: 'saved' } });
          break;
        case 'changed':
          set({ request: remindedWith(request, undefined), reminded: { is: 'changed' } });
          // The files can have been sent meanwhile, or somebody ended the Request.
          view.uploads?.look();
          break;
        case 'wrong':
          set({ reminded: { is: 'wrong', day: said.day } });
          break;
        case 'limit':
          set({ reminded: { is: 'limit', nextAt: said.nextAt } });
          break;
        default:
          set({ reminded: { is: said.result } });
      }
    }
    later();
  }

  /**
   * Only the server knows whether it is closed. But whoever pressed wants nothing any more of what
   * is still on its way, and an answer that says that it is closed must not open it again.
   */
  async function leave() {
    if (view.busy || link === undefined) {
      return;
    }
    const mine = begin();
    const before = wanted;
    dropRequest();
    set({ busy: true, copy: undefined, formAgain: undefined });
    const isClosed = await leaveLink(link).then(
      () => true,
      () => false,
    );
    // Meanwhile somebody can have wanted it again, or another link. Its time can also be over, or
    // the page can have asked about it by itself, and then it is closed all the same.
    if (before !== wanted || isStopped) {
      return;
    }
    if (isClosed) {
      token = undefined;
      link = undefined;
      forgetLink();
      go({ at: 'left' });
    } else if (mine === round) {
      go({ at: 'not-left' });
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
    /** React does this twice in development. The second time, only the ID is in the address. */
    start: () => {
      isStopped = false;
      const clock = setInterval(tick, 1000);
      window.addEventListener('hashchange', onAddress);
      window.addEventListener('pageshow', onShow);
      window.addEventListener('pagehide', onHide);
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
        window.removeEventListener('pagehide', onHide);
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
    readAgain: () => {
      wasRefused = false;
      void read();
    },
    readFormAgain: () => {
      if (view.formAgain !== 'coming') {
        void read(true);
      }
    },
    download: () => {
      void download();
    },
    /** The picture that the page shows. It was recorded when it came. */
    savePicture: () => {
      const { request, picture } = view;
      if (picture && typeof request !== 'string') {
        giveBack?.();
        const ending = picture.type === 'image/png' ? 'png' : 'jpg';
        giveBack = saveFile(picture, `${request.reference}-form.${ending}`);
        set({ copy: { is: 'given' } });
      }
    },
    answer: (given: Answer) => {
      void answer(given);
    },
    /** Another question, or none: what became of the one before is no news any more. */
    askAnother: () => {
      set({ answered: undefined, reminded: undefined });
    },
    remindMe: (day: string) => {
      void remindMe(day);
    },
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
