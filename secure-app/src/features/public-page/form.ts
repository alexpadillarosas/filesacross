import type { Authority, TypedSigner, WrongSignature } from '../../api/forms';
import type {
  AskedCode,
  NamedPractice,
  PublicForm,
  TypedForm,
  WrongField,
  WrongInForm,
} from '../../api/publicForms';

/** The page that says how it goes is the first one, and everything before the form is made. */
export const PLACES = [
  'start',
  'whom',
  'person',
  'contact',
  'practices',
  'helper',
  'whole',
  'address',
  'code',
  'confirm',
  'sign',
] as const;
export type Place = (typeof PLACES)[number];
export type Step = Exclude<Place, 'start'>;
/** What comes before the whole form. */
export type Question = Exclude<Step, 'whole' | 'address' | 'code' | 'confirm' | 'sign'>;

export const placeOf = (place: Place) => PLACES.indexOf(place);
const WHOLE = placeOf('whole');

/** What is typed about an Old Practice before it is on the form. */
export interface Draft {
  /** Searching, or typing both because it isn't in the list. */
  at: 'search' | 'type';
  text: string;
  name: string;
  suburb: string;
  /** Which one of the form is corrected with it. */
  place?: number;
}

export const NO_DRAFT: Draft = { at: 'search', text: '', name: '', suburb: '' };

/**
 * What somebody typed. It is only in the memory of this page. What belongs to both ways stays when
 * somebody chooses the other one: the email address and the phone number are those of whoever is at
 * the page.
 */
export interface Typed {
  /** Names the form, and is another one for each new one. */
  form: string;
  whom: 'me' | 'other' | undefined;
  /** The Patient, as the next two. */
  name: string;
  dateOfBirth: string;
  previousName: string;
  email: string;
  phone: string;
  /** Of the Patient, only when somebody else signs, as the next four. */
  theirEmail: string;
  theirPhone: string;
  signer: string;
  authority: Authority | undefined;
  words: string;
  /** Only when the Patient signs. */
  isHelped: boolean;
  helper: string;
  practices: readonly NamedPractice[];
  draft: Draft;
}

export const nothingTyped = (): Typed => ({
  form: crypto.randomUUID(),
  whom: undefined,
  ...{ name: '', dateOfBirth: '', previousName: '', email: '', phone: '' },
  ...{ theirEmail: '', theirPhone: '', signer: '', authority: undefined, words: '' },
  ...{ isHelped: false, helper: '', practices: [], draft: NO_DRAFT },
});

/** Whether anything would be lost. */
export const isAnythingTyped = (typed: Typed) =>
  JSON.stringify({ ...typed, form: '' }) !== JSON.stringify({ ...nothingTyped(), form: '' });

/** Only what belongs to the way that was chosen. */
export function toSend(typed: Typed): TypedForm {
  const { form, name, dateOfBirth, previousName, practices } = typed;
  const common = { form, name, dateOfBirth, previousName, oldPractices: [...practices] };
  if (typed.whom !== 'other') {
    const { email, phone, isHelped, helper } = typed;
    return { ...common, email, phone, ...(isHelped && { helper }) };
  }
  const { authority, words } = typed;
  const signer: TypedSigner = {
    ...{ name: typed.signer, email: typed.email, phone: typed.phone },
    ...(authority && { authority }),
    ...(authority === 'OTHER' && { words }),
  };
  return { ...common, email: typed.theirEmail, phone: typed.theirPhone, signer };
}

/** The same field has another meaning for the server when somebody else signs. */
export function stepOf(field: WrongField): Question {
  switch (field) {
    case 'NAME':
    case 'DATE_OF_BIRTH':
    case 'PREVIOUS_NAME':
      return 'person';
    case 'EMAIL':
    case 'PHONE':
    case 'CONTACT':
    case 'SIGNER_NAME':
    case 'SIGNER_EMAIL':
    case 'SIGNER_PHONE':
    case 'AUTHORITY':
    case 'AUTHORITY_WORDS':
      return 'contact';
    case 'OLD_PRACTICES':
    case 'OLD_PRACTICE':
    case 'OLD_PRACTICE_NAME':
    case 'OLD_PRACTICE_SUBURB':
      return 'practices';
    case 'HELPER':
      return 'helper';
  }
}

export const isEmpty = (text: string) => text.trim() === '';

const FEWEST_LETTERS = 3;

/**
 * Whether one word has enough letters to search for it. The server counts them in the same way: an
 * accent, an apostrophe or a digit ends no word, but is no letter either.
 */
export function hasLongWord(text: string): boolean {
  let letters = 0;
  for (const sign of text.normalize('NFKD')) {
    if (/\p{L}/u.test(sign)) {
      letters++;
      if (letters === FEWEST_LETTERS) {
        return true;
      }
    } else if (!/[\p{M}\p{N}\p{Cf}'\u2019`]/u.test(sign)) {
      letters = 0;
    }
  }
  return false;
}

const isAboutTyped = ({ field }: WrongInForm) =>
  field === 'OLD_PRACTICE_NAME' || field === 'OLD_PRACTICE_SUBURB';

/** The first Old Practice whose own words are wrong, in the fields where it can be corrected. */
export function draftOfWrong(
  practices: readonly NamedPractice[],
  wrong: readonly WrongInForm[],
): Draft | undefined {
  const place = wrong.find((one) => one.place !== undefined && isAboutTyped(one))?.place;
  const one = place === undefined ? undefined : practices[place];
  return one && place !== undefined ? draftOf(one, place) : undefined;
}

export const draftOf = ({ name, suburb }: NamedPractice, place: number): Draft => ({
  ...NO_DRAFT,
  ...{ at: 'type', name, suburb, place },
});

/** What can be seen without the server, which checks everything again. */
export function wrongIn(typed: Typed, step: Question): WrongInForm[] {
  const wrong: WrongInForm[] = [];
  const need = (field: WrongField, text: string) => {
    if (isEmpty(text)) {
      wrong.push({ field, fault: 'MISSING' });
    }
  };
  switch (step) {
    case 'person':
      need('NAME', typed.name);
      need('DATE_OF_BIRTH', typed.dateOfBirth);
      break;
    case 'contact':
      if (typed.whom !== 'other') {
        need('EMAIL', typed.email);
        break;
      }
      need('CONTACT', typed.theirEmail + typed.theirPhone);
      need('SIGNER_NAME', typed.signer);
      need('SIGNER_EMAIL', typed.email);
      need('AUTHORITY', typed.authority ?? '');
      if (typed.authority === 'OTHER') {
        need('AUTHORITY_WORDS', typed.words);
      }
      break;
    case 'practices':
      if (typed.practices.length === 0) {
        wrong.push({ field: 'OLD_PRACTICES', fault: 'MISSING' });
      }
      break;
    case 'helper':
      if (typed.isHelped) {
        need('HELPER', typed.helper);
      }
      break;
    case 'whom':
      break;
  }
  return wrong;
}

export function stepAfter(step: Question, typed: Typed): Step {
  switch (step) {
    case 'whom':
      return 'person';
    case 'person':
      return 'contact';
    case 'contact':
      return 'practices';
    case 'practices':
      return typed.whom === 'other' ? 'whole' : 'helper';
    case 'helper':
      return 'whole';
  }
}

/** Where the codes go. Messages too, later. */
export const addressOf = (typed: Typed) => typed.email.trim();

/** Every text that is signed, in the order in which it is read. */
const textsOf = (form: PublicForm) => [
  form.intro,
  ...form.details.map(({ label, value }) => `${label}: ${value}`),
  ...(form.who
    ? [...form.who.details.map(({ label, value }) => `${label}: ${value}`), form.who.text]
    : []),
  ...form.oldPractices,
  ...form.know,
  form.agreement,
];

/** What a form says that the other one doesn't. */
function onlyIn(one: PublicForm, other: PublicForm | undefined): string[] {
  const known = new Set(other && textsOf(other));
  return textsOf(one).filter((text) => !known.has(text));
}

/** What somebody who has read the one before doesn't know yet. */
export interface Changed {
  added: readonly string[];
  gone: readonly string[];
}

export const changedIn = (before: PublicForm | undefined, now: PublicForm): Changed => ({
  added: onlyIn(now, before),
  gone: before ? onlyIn(before, now) : [],
});

/** Why a step after the whole form led no further. */
export type Trouble =
  /** As many codes as can be sent within an hour. */
  | { is: 'limit' }
  /** Nobody knows whether a code was sent. */
  | { is: 'not-asked' }
  | { is: 'not-a-code' }
  | { is: 'wrong-code' }
  | { is: 'blocked'; minutes: number }
  /** Nobody knows whether the code was right. */
  | { is: 'not-entered' }
  | { is: 'missing'; missing: readonly WrongSignature[] }
  /** Nobody knows whether it was signed. */
  | { is: 'unsure' }
  | { is: 'too-many-tries' }
  /** @param wait in minutes, after too many calls from this network */
  | { is: 'too-busy'; about: Doing; wait: number };

/** What is on its way. */
export type Doing = 'ask' | 'enter' | 'sign';

/** Everything between the whole form and its signature. */
export interface Signing {
  /** The last code that was asked for, and for which address. */
  asked: (AskedCode & { email: string; times: number }) | undefined;
  /** The address that was confirmed for this form. Another one needs its own code. */
  confirmed: string | undefined;
  doing: Doing | undefined;
  trouble: Trouble | undefined;
  /** The form says something else than what was read. */
  changed: Changed | undefined;
  /** The server doesn't know the confirmed address any more. */
  isCodeNeeded: boolean;
}

const NOT_SIGNING: Signing = {
  ...{ asked: undefined, confirmed: undefined, doing: undefined, trouble: undefined },
  ...{ changed: undefined, isCodeNeeded: false },
};

/** Without capitals and with single spaces, as far as the page can tell. The server knows more. */
const wordsOf = ({ name, suburb, state }: NamedPractice) =>
  JSON.stringify(
    [name, suburb]
      .map((text) => text.trim().split(/\s+/).join(' ').toLowerCase())
      .concat(state ?? ''),
  );

/** @param place of the one that is corrected, which can stay as it is */
export const isThere = (
  practices: readonly NamedPractice[],
  one: NamedPractice,
  place?: number,
): boolean => practices.some((other, at) => at !== place && wordsOf(other) === wordsOf(one));

export interface FormState {
  typed: Typed;
  at: Place;
  /** How far somebody came, so that the browser can't go to a place that isn't filled in yet. */
  furthest: number;
  wrong: readonly WrongInForm[];
  /** The form with what is typed now. Gone with the next letter. */
  ready: PublicForm | undefined;
  /** Whether the next button leads to the whole form, and not to the next step. */
  isCorrecting: boolean;
  isBusy: boolean;
  /** The server didn't check it. */
  failed: Failed | undefined;
  /** Whether "Clear everything?" waits for an answer. */
  isClearing: boolean;
  signing: Signing;
  /** How many signatures of this form nobody has heard of yet, also after somebody moved on. */
  onTheirWay: number;
  /**
   * The form before this empty one was signed, and nothing else of it is known here: as it was
   * last, or before it was changed.
   */
  signed: 'now' | 'before' | undefined;
}

/** Whether a code for the address on the form was asked for that can still be typed. */
export const isAsked = ({ typed, signing }: FormState) => signing.asked?.email === addressOf(typed);

export const isConfirmed = ({ typed, signing }: FormState) =>
  signing.confirmed !== undefined && signing.confirmed === addressOf(typed);

/** No place without what it needs: a code that was asked for, or an address that is confirmed. */
function allowed(state: FormState, at: Place): Place {
  switch (at) {
    case 'helper':
      // Nobody is asked for a helper when somebody else signs.
      return state.typed.whom === 'other' ? 'practices' : at;
    case 'code':
      return !isConfirmed(state) && isAsked(state) ? at : 'address';
    case 'confirm':
    case 'sign':
      return isConfirmed(state) ? at : 'address';
    default:
      return at;
  }
}

/** @param wait in minutes, after too many calls from this network */
export interface Failed {
  wait?: number;
}

export const freshForm = (): FormState => ({
  typed: nothingTyped(),
  ...{ at: 'start', furthest: 0, wrong: [], ready: undefined },
  ...{ isCorrecting: false, isBusy: false, failed: undefined, isClearing: false },
  ...{ signing: NOT_SIGNING, onTheirWay: 0, signed: undefined },
});

export type FormAction =
  | { is: 'type'; part: Partial<Typed> }
  | { is: 'go'; to: Step; isCorrecting?: boolean }
  /** The browser went back or forward. */
  | { is: 'moved'; to: number; isCorrecting: boolean }
  | { is: 'refuse'; wrong: readonly WrongInForm[] }
  | { is: 'send'; doing?: Doing }
  | { is: 'fail'; failed: Failed }
  | { is: 'correct'; wrong: readonly WrongInForm[]; to: Step }
  | { is: 'ready'; ready: PublicForm }
  /** @param isHere as below */
  | { is: 'asked'; email: string; code: AskedCode; isHere: boolean }
  /** @param isHere whether whoever did it still waits for the answer */
  | { is: 'confirmed'; email: string; isHere: boolean }
  | { is: 'trouble'; trouble: Trouble }
  | { is: 'code-needed' }
  | { is: 'changed'; now: PublicForm }
  /** @param as how it is signed: as it was last, or before it was changed */
  | { is: 'signed'; as: 'now' | 'before' }
  /** Somebody heard what became of a signature, or nobody ever will. */
  | { is: 'heard' }
  /** Somebody is asked whether all of it goes, and nothing else happens meanwhile. */
  | { is: 'ask-to-clear' }
  | { is: 'keep' }
  | { is: 'clear' };

export function change(state: FormState, action: FormAction): FormState {
  const { signing } = state;
  /** Nothing is on its way any more, and nothing is said about it. */
  const quiet: Signing = {
    ...signing,
    ...{ doing: undefined, trouble: undefined, changed: undefined, isCodeNeeded: false },
  };
  switch (action.is) {
    case 'type': {
      const typed = { ...state.typed, ...action.part };
      return { ...state, typed, ready: undefined, failed: undefined };
    }
    case 'go': {
      const { to, isCorrecting = false } = action;
      const furthest = Math.max(state.furthest, placeOf(to));
      return {
        ...state,
        ...{ at: to, furthest, isCorrecting, wrong: [], failed: undefined, signing: quiet },
      };
    }
    case 'moved': {
      const most = state.ready ? state.furthest : Math.min(state.furthest, WHOLE - 1);
      const at = PLACES[Math.max(0, Math.min(action.to, most))] ?? 'start';
      return {
        ...state,
        ...{ at: allowed(state, at), wrong: [], isCorrecting: action.isCorrecting },
        ...{ isBusy: false, failed: undefined, signing: quiet, signed: undefined },
      };
    }
    case 'refuse':
      return { ...state, wrong: action.wrong, failed: undefined };
    case 'send':
      return {
        ...state,
        ...{ isBusy: true, wrong: [], failed: undefined },
        onTheirWay: state.onTheirWay + (action.doing === 'sign' ? 1 : 0),
        signing: { ...quiet, doing: action.doing },
      };
    case 'fail':
      return { ...state, isBusy: false, failed: action.failed, signing: quiet };
    case 'correct': {
      const draft = draftOfWrong(state.typed.practices, action.wrong);
      return {
        ...state,
        ...(draft && { typed: { ...state.typed, draft } }),
        ...{ isBusy: false, isCorrecting: true, at: action.to, wrong: action.wrong },
        signing: quiet,
      };
    }
    case 'ready':
      return {
        ...state,
        // Whatever came after it was about another text, so nobody is there before reading this one.
        ...{ isBusy: false, isCorrecting: false, at: 'whole', furthest: WHOLE },
        ...{ wrong: [], ready: action.ready, signing: quiet },
      };
    case 'asked': {
      const { email, code } = action;
      const times = signing.asked?.email === email ? signing.asked.times + 1 : 1;
      const asked = { ...code, email, times };
      return action.isHere
        ? {
            ...state,
            ...{ isBusy: false, at: 'code', furthest: Math.max(state.furthest, placeOf('code')) },
            signing: { ...quiet, asked },
          }
        : // It is on its way all the same, so nobody needs another one.
          { ...state, signing: { ...signing, asked } };
    }
    case 'confirmed': {
      // The others that were sent for this form don't work any more.
      const confirmed = { asked: undefined, confirmed: action.email };
      return action.isHere
        ? {
            ...state,
            ...{ isBusy: false, at: 'confirm' },
            furthest: Math.max(state.furthest, placeOf('confirm')),
            signing: { ...quiet, ...confirmed },
          }
        : { ...state, signing: { ...signing, ...confirmed } };
    }
    case 'trouble':
      return { ...state, isBusy: false, signing: { ...quiet, trouble: action.trouble } };
    case 'code-needed':
      return {
        ...state,
        ...{ isBusy: false, at: 'address', furthest: placeOf('address') },
        signing: { ...NOT_SIGNING, isCodeNeeded: true },
      };
    case 'changed':
      return {
        ...state,
        ...{ isBusy: false, at: 'whole', furthest: WHOLE, ready: action.now },
        signing: { ...quiet, changed: changedIn(state.ready, action.now) },
      };
    case 'signed':
      return { ...freshForm(), signed: action.as };
    case 'heard':
      return { ...state, onTheirWay: Math.max(0, state.onTheirWay - 1) };
    case 'ask-to-clear':
      return {
        ...state,
        isBusy: false,
        isClearing: true,
        signing: { ...signing, doing: undefined },
      };
    case 'keep':
      return { ...state, isClearing: false };
    case 'clear':
      return freshForm();
  }
}
