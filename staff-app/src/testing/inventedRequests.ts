import { LAVENDER } from '@filesacross/ui-tokens/palettes';
import type { OpenedRequest } from '../api/requests';
import { nameOfPalette } from '../api/palette';

/** An invented server with one Request in every situation, for the tests of its page and of the Map. */

export const PRACTICE = '0190c1a0-0000-7000-8000-00000000000b';
export const EMAIL = 'robin@clinic.example';
export const PATIENT = 'Quokka Inventedson';
export const REFERENCE = '7KQ-4TX';
/** Everything in the answers that says something about the Patient. */
export const WORDS_ABOUT_PATIENT =
  /Quokka|Inventedson|Earlier Quill|patient\.example|1961|0491 570 006|Signa Tory|Told us about|Asked twice|1 March 2027|2012/;

export type Answer = (request: Request) => Response | Promise<Response>;
const OURS = nameOfPalette(LAVENDER);

export const problem =
  (status: number, code: string, more: object = {}): Answer =>
  () =>
    Response.json(
      { type: 'about:blank', status, code, ...more },
      { status, headers: { 'Content-Type': 'application/problem+json' } },
    );
export const saved: Answer = () => new Response(null, { status: 204 });
export const json =
  (value: unknown): Answer =>
  () =>
    Response.json(value);
export const session = (more: object = {}): Answer =>
  json({
    ...{ role: 'PRACTICE_ADMIN', state: 'SIGNED_IN', practice: PRACTICE, email: EMAIL },
    ...{ mode: 'SYSTEM', modeVersion: 0, palette: OURS, startPalette: OURS, paletteVersion: 0 },
    ...{ endsInSeconds: 28_800, warnInSeconds: 28_200, suspended: false, helpEnded: false },
    ...{ newRequestsStopped: false, timeZone: 'Australia/Sydney' },
    ...more,
  });

const AT = '2026-12-20T13:30:00Z';
export const HARBOUR = {
  ...{ id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' },
  ...{ phone: '0255501234', listing: 'https://listing.example/', emailState: 'CONFIRMED' },
};
const reopening = { to: 'READY_TO_SEND', day: '2027-06-20', othersWait: false };
const stop = { others: 0, keptDays: 30, canWithdraw: true, telling: 'NOBODY', reopening };
const sending = {
  ...{ version: 3, address: 'records@old.example', confirmedOn: '2026-11-02', missing: [] },
  ...{ urgent: false, others: [] },
};
const sent = {
  address: 'records@old.example',
  urgent: false,
  emailState: 'DELIVERED',
  earlier: [],
};
const reminders = {
  ...{ sent: 1, most: 4, firstDay: '2026-12-25', lastDay: '2027-06-07' },
  ...{ linkWorks: true, goOn: true },
};
const linkTime = {
  ...{ until: '2027-02-18T13:30:00Z', untilDay: '2027-02-19', moves: 0 },
  ...{ extendedTo: '2027-03-22', last: false, onHold: false },
};
const signedForm = {
  ...{ at: AT, method: 'DRAWN', device: 'TABLET', canCheck: true },
  signer: { name: 'Signa Tory', authority: 'PARENT', isNamedLikePatient: false },
};
const patientCheck = { version: 2, state: 'RECORDED', kind: 'MATCHED', by: 'Lee Clinic', at: AT };
/** The form was emailed, and nobody signed it. */
const emailed = {
  ...{ form: 'link', at: AT, by: 'Lee Clinic' },
  ...{ until: '2027-01-03', endsSoon: false, state: 'SENT' },
};
const lastEmail = { form: 'link', address: 'signer@patient.example', isOffered: true };
const answer = { id: 'answer', kind: 'NEEDS_HELP', reason: 'Asked twice for Quokka', at: AT };
/** Nothing waits for anybody. */
export const waiting = {
  ...{ needsAction: false, reasons: [], calls: [] },
  ...{ firstDay: '2026-12-25', lastDay: '2027-01-07', practiceName: 'Invented Clinic' },
};
/** The Old Practice must be phoned. */
const toPhone = (reason: string) => ({
  ...waiting,
  needsAction: true,
  reasons: [{ reason, about: 'OLD_PRACTICE' }],
  calls: [{ about: 'OLD_PRACTICE', version: 'v1', phone: HARBOUR.phone, ids: [] }],
});
const base = {
  waiting,
  ...{ id: 'one', pack: 'pack', packVersion: 1, reference: REFERENCE, since: AT, days: 4 },
  ...{ patient: PATIENT, dateOfBirth: '1961-04-03', previousName: 'Earlier Quill' },
  ...{ email: 'quokka@patient.example', phone: '0491570006', someoneElseSigns: true },
  ...{ appointment: '2027-03-01', canCheckPatient: false, notBelieved: false, missing: [] },
  ...{ frozen: false, othersWait: false },
  ...{
    answers: [],
    sentOthers: [],
    filesDeleted: false,
    perhapsWrong: [],
    rounds: [],
    askedFiles: [],
    ended: [],
    refusedToo: [],
    oldPractice: HARBOUR,
    stop,
    signedForm,
  },
  history: [{ id: 'event', event: 'SIGNING_PACK_PREPARED', at: AT, changed: [], actor: 'PERSON' }],
  notes: [{ id: 'note', author: 'Lee Clinic', text: 'Told us about a move', at: AT }],
  ...{ moreHistory: true, moreNotes: true },
};

/** What the page needs to ask for more files. */
export const MORE_FILES = {
  ...{ newest: 'round-1', address: 'records@old.example', confirmedOn: '2026-11-02', missing: [] },
  ...{ others: [], lastTime: false },
};

const file = { id: 'file-1', size: 1_258_291, number: 1, compared: 'MATCHED', blocked: false };
/** Two files. The name of each says whose it is. */
export const ROUND = {
  ...{ id: 'round-1', deletedOn: '2027-01-20' },
  ...{ round: 1, receivedAt: AT, senderName: 'Rita Receptionist', kind: 'FULL', leftOut: [] },
  forMore: false,
  files: [
    { ...file, name: 'Inventedson record.pdf', savedAs: '7KQ-4TX-1.pdf' },
    {
      ...{ ...file, id: 'file-2', size: 900, number: 2, compared: 'NOT_FOUND' },
      ...{ name: 'Quokka scan.jpg', savedAs: '7KQ-4TX-2.jpg', firstDownloadedAt: AT },
    },
  ],
};

const LEFT_OUT = [{ why: 'PASSWORD', count: 1 }];

/** Each with other actions. The names say what somebody can do there. */
export const SITUATIONS = {
  toSign: {
    ...{ status: 'WAITING_FOR_SIGNATURE', canCheckPatient: true, signedForm: undefined },
    lastEmail,
  },
  fromWebsite: {
    ...{ status: 'NEW_FROM_WEBSITE', stop: undefined },
    oldPractice: { id: 'typed', name: 'Old Wharf Clinic', suburb: 'Geelong' },
    signedForm: { ...signedForm, device: 'PUBLIC_PAGE' },
  },
  toSend: { status: 'READY_TO_SEND', canCheckPatient: true, patientCheck, sending },
  notChecked: {
    ...{ status: 'READY_TO_SEND', canCheckPatient: true },
    sending: { ...sending, missing: ['PATIENT_CHECK', 'SIGNER_CHECK'] },
  },
  leaving: {
    ...{ status: 'READY_TO_SEND', patientCheck },
    sending: {
      ...sending,
      pending: { by: 'Lee Clinic', address: sending.address, millisecondsLeft: 60_000 },
    },
  },
  sent: { status: 'SENT', patientCheck, sent },
  pausable: {
    ...{ status: 'SENT', patientCheck },
    sent: { ...sent, reminders: { ...reminders, nextOn: '2026-12-29' } },
  },
  paused: {
    ...{ status: 'OPENED', patientCheck },
    sent: {
      ...sent,
      reminders: {
        ...{ ...reminders, nextOn: '2027-01-15', pausedUntil: '2027-01-15' },
        pauseReason: 'Told us about a move',
      },
    },
  },
  locked: {
    ...{ status: 'OPENED', patientCheck, sent: { ...sent, lockedAt: AT } },
    waiting: toPhone('LOCKED'),
  },
  extendable: {
    ...{ status: 'OPENED', patientCheck, sent, linkTime },
    waiting: {
      ...{ ...waiting, needsAction: true },
      reasons: [{ reason: 'LINK_ENDS', day: '2026-12-27' }],
    },
  },
  asksForHelp: {
    ...{ status: 'CANNOT_UPLOAD', patientCheck, sent, answers: [answer] },
    waiting: toPhone('CANNOT_UPLOAD'),
    resume: { until: '2027-01-20T13:30:00Z', link: 'WORKS' },
  },
  refused: {
    ...{ status: 'REFUSED', patientCheck, sent },
    waiting: toPhone('REFUSED'),
    answers: [{ ...answer, kind: 'NOT_A_PATIENT' }],
  },
  toSendAgain: {
    ...{ status: 'SENT', patientCheck, sending },
    sent: { ...sent, addressNews: 'REPLACED' },
    waiting: toPhone('ADDRESS_REPLACED'),
  },
  /** Somebody must phone whoever signed, and can't email them. */
  tellSigner: {
    ...{ status: 'SENT', patientCheck, sent },
    waiting: {
      ...waiting,
      needsAction: true,
      reasons: [{ reason: 'TELL_PATIENT', about: 'PATIENT', message: 'SENT' }],
      calls: [
        {
          ...{ about: 'PATIENT', version: 'v2', ids: ['call-1'] },
          ...{ name: 'Signa Tory', signer: true, phone: '0491570006' },
        },
      ],
    },
  },
  arriving: { status: 'BEING_CHECKED', patientCheck, sent },
  arrived: {
    ...{ status: 'RECEIVED', patientCheck, sent, stop: undefined, rounds: [ROUND] },
    received: { at: AT, files: 2, leftOut: [] },
  },
  /** Nobody has confirmed them yet, and every one was downloaded. */
  toConfirm: {
    ...{ status: 'RECEIVED', patientCheck, sent, stop: undefined },
    rounds: [{ ...ROUND, files: ROUND.files.map((one) => ({ ...one, firstDownloadedAt: AT })) }],
    received: { at: AT, files: 2, leftOut: [] },
    blocking: { keptDays: 7, files: [], waiting: false },
  },
  /** One was somebody else's, and nobody has asked for the right one yet. */
  roundWaits: {
    ...{ status: 'RECEIVED', patientCheck, sent, stop: undefined, moreFiles: MORE_FILES },
    blocking: {
      keptDays: 7,
      files: [{ round: 1, at: AT, files: 1, deletedOn: '2027-01-02' }],
      waiting: true,
    },
  },
  notCollected: {
    ...{ status: 'NOT_COLLECTED', patientCheck, sent },
    waiting: toPhone('NOT_COLLECTED'),
  },
  /** Something is missing in what came. */
  toAskForMore: {
    ...{ status: 'RECEIVED', patientCheck, sent, stop: undefined, rounds: [ROUND] },
    ...{ received: { at: AT, files: 2, leftOut: [] }, moreFiles: MORE_FILES },
  },
  /** The Old Practice can still add what is missing. */
  canBeAdded: {
    ...{ status: 'RECEIVED', patientCheck, sent, stop: undefined, moreFiles: MORE_FILES },
    ...{ received: { at: AT, files: 2, leftOut: LEFT_OUT } },
    rounds: [
      {
        ...{ ...ROUND, leftOut: LEFT_OUT },
        files: ROUND.files.map((one) => ({ ...one, firstDownloadedAt: AT })),
      },
    ],
    adding: { until: '2026-12-30', files: 0, missing: 1, lost: false },
  },
  twice: {
    ...{ status: 'READY_TO_SEND', patientCheck, twice: 'OPEN' },
    ...{ namedAs: { name: 'Old Harbour', suburb: 'Nowra', state: 'NSW' }, sending },
  },
  finished: {
    ...{ status: 'CLOSED', patientCheck, sent, stop: undefined, closedReason: 'CLOSED_BY_STAFF' },
    ...{ closedChoice: 'OTHER', closedNote: 'Told us about a move', told: 'NOT_TOLD' },
  },
  reopenable: {
    ...{ status: 'CLOSED', patientCheck, sent, stop: undefined, closedReason: 'CLOSED_BY_STAFF' },
    ...{ closedChoice: 'OTHER', closedNote: 'Told us about a move', told: 'EMAILED' },
    reopening,
  },
  signatureTooOld: {
    ...{ status: 'CLOSED', patientCheck, sent, stop: undefined, closedReason: 'EXPIRED' },
    reopening: { why: 'SIGNATURE_TOO_OLD', day: '2026-12-19', othersWait: false },
  },
  complete: {
    ...{ status: 'COMPLETE', patientCheck, sent, stop: undefined },
    confirmed: { at: AT, by: 'Robin Reception' },
  },
  rejected: {
    ...{ status: 'WAITING_FOR_SIGNATURE', canCheckPatient: true, signedForm: undefined },
    oldPractice: { ...HARBOUR, rejected: true },
  },
  merged: {
    ...{ status: 'WAITING_FOR_SIGNATURE', canCheckPatient: true, signedForm: undefined },
    staying: { ...HARBOUR, id: 'bay', name: 'Bay Clinic' },
  },
  onHold: {
    ...{ status: 'CANNOT_UPLOAD', patientCheck, sent, answers: [answer] },
    resume: { until: '2027-01-20T13:30:00Z', link: 'ON_HOLD' },
  },
  linkEnded: {
    ...{ status: 'CANNOT_UPLOAD', patientCheck, sent, answers: [answer] },
    resume: { link: 'ENDED' },
  },
  child: {
    ...{ status: 'WAITING_FOR_SIGNATURE', canCheckPatient: true, signedForm: undefined },
    ...{ dateOfBirth: '2012-04-03', someoneElseSigns: false },
  },
  signedOnPaper: {
    ...{ status: 'READY_TO_SEND', patientCheck, signedForm: undefined },
    paperForm: {
      ...{ kind: 'PDF', signedOn: '2026-12-19', version: 2, at: AT, by: 'Lee Clinic' },
      ...{ signer: signedForm.signer, canCheck: true },
    },
    sending,
  },
  withOthers: {
    ...{ status: 'WAITING_FOR_SIGNATURE', canCheckPatient: true, signedForm: undefined },
    stop: { ...stop, others: 2 },
  },
} as const;
export type Situation = keyof typeof SITUATIONS;

/** A status that the server has and that isn't here doesn't compile. */
export const SITUATION_OF: Record<NonNullable<OpenedRequest['status']>, Situation> = {
  WAITING_FOR_SIGNATURE: 'toSign',
  NEW_FROM_WEBSITE: 'fromWebsite',
  READY_TO_SEND: 'toSend',
  SENT: 'sent',
  OPENED: 'locked',
  CANNOT_UPLOAD: 'asksForHelp',
  REFUSED: 'refused',
  BEING_CHECKED: 'arriving',
  RECEIVED: 'arrived',
  NOT_COLLECTED: 'notCollected',
  COMPLETE: 'complete',
  CLOSED: 'finished',
};

export const requestIn = (situation: Situation, more: object = {}) => ({
  ...base,
  ...SITUATIONS[situation],
  ...more,
});

/** What the Map says about it. A finished one isn't there. */
export function rowOf(shown: ReturnType<typeof requestIn>, more: object = {}) {
  const { id, pack, reference, patient, status, oldPractice } = shown;
  const {
    sending: now,
    sent: gone,
    resume,
    adding,
  } = shown as {
    sending?: object;
    sent?: object;
    resume?: { link: string };
    adding?: { sentAt?: string };
  };
  return {
    ...{ id, reference, patient, status },
    aboutToLeave: Boolean(now && 'pending' in now),
    needsAction: shown.waiting.needsAction,
    locked: Boolean(gone && 'lockedAt' in gone),
    onHold: resume?.link === 'ON_HOLD',
    ...(status === 'RECEIVED' && { newestRound: 1 }),
    ...(adding?.sentAt !== undefined && { addedAt: adding.sentAt }),
    oldPractice: {
      ...{ id: oldPractice.id, name: oldPractice.name },
      suburb: oldPractice.suburb,
      ...('state' in oldPractice ? { state: oldPractice.state } : { typedIn: pack }),
    },
    ...more,
  };
}

const P = `practices/${PRACTICE}`;
export const OPEN_ONE = `POST ${P}/requests/one/open`;
export const ON_MAP = `GET ${P}/requests/open`;
export const MARK = `GET ${P}/requests/open/mark`;
export const LIST = `POST ${P}/requests/list`;
export const ENTRY = `GET ${P}/directory/entries/harbour`;

export const PAPER = `GET ${P}/requests/one/paper-form`;

/** What the server says about the scan of a form on paper. Without anything more, there is none. */
export const scanIn = (more: object = {}) => ({
  ...{ canPrint: true, canAttach: true, lookedAt: false },
  limits: { size: 20_971_520, partSize: 16_777_216, endings: ['jpeg', 'jpg', 'pdf', 'png'] },
  ...more,
});
export const scanFile = (more: object = {}) => ({
  ...{ id: 'file-1', kind: 'PDF', size: 4, modified: 1, partSize: 16_777_216 },
  ...{ state: 'READY', begun: [], late: false },
  ...more,
});

export const map = (mark: string, ...requests: object[]): Answer =>
  json({ requests, now: { mark, askAgainSeconds: 15 } });
export const mark = (value: string): Answer => json({ mark: value, askAgainSeconds: 15 });
export const overview = (oldPractice: object = {}, more: object = {}): Answer =>
  json({
    oldPractice: { ...HARBOUR, ...oldPractice },
    ...{ address: 'CONFIRMED', changeProposed: false, missingChecks: [] },
    ...{ needsSecond: false, onlyFilesAcross: false },
    ...more,
  });

/** Everything that the page and the Map ask for one Request in this situation. */
export function answersIn(situation: Situation, role = 'PRACTICE_ADMIN'): Record<string, Answer> {
  const shown = requestIn(situation);
  const isEnded = shown.status === 'CLOSED' || shown.status === 'COMPLETE';
  const rows = isEnded ? [] : [rowOf(shown)];
  return {
    'GET session': session({ role }),
    [`GET ${P}`]: json({
      name: 'Invented Clinic',
      check: { version: 1, checked: true, stopped: false, changed: [] },
    }),
    [ON_MAP]: map('m1', ...rows),
    [MARK]: mark('m1'),
    [LIST]: json({ requests: [], next: null, now: { mark: 'm1', askAgainSeconds: 15 } }),
    [OPEN_ONE]: json(shown),
    [ENTRY]: overview(),
    [PAPER]: json(scanIn()),
    [`GET ${P}/signing-packs/pack/form`]: json({
      ...{ stage: 'NOT_OPEN', canEmail: true, emailed },
    }),
  };
}
