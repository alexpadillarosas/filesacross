import { useEffect, useId, useLayoutEffect, useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { ChoiceButton, MainButton, TextButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { nameOf, namesOf, personOf, resultOf, type People } from './result';
import { sizeOf } from './size';
import type { ShownFile, ShownRefusal, UploadStore, UploadView } from './uploads';

const isZip = (name: string) => name.toLowerCase().endsWith('.zip');

interface WhoseProps {
  file: ShownFile;
  view: UploadView;
  store: UploadStore;
  people: People;
}

/** What is asked about a file that only a person can tell apart, or what somebody said about it. */
export function Whose({ file, view, store, people }: WhoseProps) {
  const { t } = useTranslation();
  const { key, name, state, compared } = file;
  if (state === 'confirmed') {
    const isSent = typeof view.known !== 'string' && Boolean(view.known.sent);
    return (
      <div data-whose tabIndex={-1} className="flex flex-wrap gap-x-6 gap-y-2">
        <p className="font-semibold">{t('upload.whose.confirmed', namesOf(people))}</p>
        {!isSent && (
          <TextButton
            label={t('upload.whose.change')}
            about={name}
            busy={view.confirming === key}
            onClick={() => {
              store.askAgain(key);
            }}
          />
        )}
      </div>
    );
  }
  if (state !== 'question' || !compared || compared === 'MATCHED') {
    return null;
  }
  return (
    <>
      <p className="rounded-xl bg-needbg px-3 py-2 font-semibold text-need">
        {resultOf(t, name, compared, people)}
      </p>
      <p>{t(`upload.look.${compared}`, namesOf(people))}</p>
      <Opening file={file} store={store} />
      {file.isOpened && <Question file={file} view={view} store={store} people={people} />}
      {view.problems.includes('waiting') && (
        <p className="font-semibold text-need">
          {t(file.isOpened ? 'upload.whose.answerFirst' : 'upload.whose.openFirst')}
        </p>
      )}
    </>
  );
}

/** From this page when it has the file, and a browser only shows it. Otherwise on the computer. */
function Opening({ file, store }: { file: ShownFile; store: UploadStore }) {
  const { t } = useTranslation();
  const { key, name, address, isOpened } = file;
  const said = (
    <TextButton
      label={t('upload.whose.opened')}
      about={name}
      onClick={() => {
        store.open(key);
      }}
    />
  );
  const open = () => {
    store.open(key);
  };
  return (
    <>
      {isZip(name) && <p>{t('upload.whose.zip')}</p>}
      {address ? (
        <>
          <a
            href={address}
            target="_blank"
            rel="noopener"
            aria-label={`${t(isOpened ? 'upload.whose.openAgain' : 'upload.whose.open')}: ${name}`}
            onClick={open}
            // With the middle button, it opens in a tab behind this one. The right one only opens a menu.
            onAuxClick={({ button }) => {
              if (button === 1) {
                open();
              }
            }}
            className="w-full rounded-xl bg-act px-4 py-3 text-center font-bold text-on hover:bg-act2"
          >
            {t(isOpened ? 'upload.whose.openAgain' : 'upload.whose.open')}
          </a>
          {/* The browser can't show what was moved or changed since. */}
          <p>{t('upload.whose.notShown', { file: name })}</p>
          {!isOpened && said}
        </>
      ) : (
        <>
          <p>{t('upload.whose.onComputer', { file: name })}</p>
          {!isOpened && said}
        </>
      )}
    </>
  );
}

/** The two answers look the same, and nothing is chosen by itself. */
function Question({ file, view, store, people }: WhoseProps) {
  const { t } = useTranslation();
  const id = useId();
  const { key, name } = file;
  const person = personOf(people);
  const isBusy = view.confirming !== undefined || view.sending;
  return (
    <div
      data-whose
      role="group"
      tabIndex={-1}
      aria-labelledby={`${id}-question`}
      aria-describedby={person.previous ? `${id}-previous` : undefined}
      className="grid gap-3"
    >
      <p id={`${id}-question`} className="text-lg font-bold">
        {t('upload.whose.question', person)}
      </p>
      {person.previous && <p id={`${id}-previous`}>{t('upload.whose.previous', person)}</p>}
      <div className="grid auto-rows-fr gap-3 sm:grid-cols-2">
        <ChoiceButton
          label={t('upload.whose.yes', person)}
          about={name}
          busy={isBusy}
          onClick={() => {
            store.confirm(key, true);
          }}
        />
        <ChoiceButton
          label={t('upload.whose.no')}
          about={name}
          busy={isBusy}
          onClick={() => {
            store.confirm(key, false);
          }}
        />
      </div>
    </div>
  );
}

interface NotTheirsProps {
  file: ShownRefusal;
  people: People;
  /** Whether another file would be left to send. */
  hasOthers: boolean;
  /** Whether the page has a button to ask for help. It hasn't for a file that was missing. */
  canAskForHelp: boolean;
  /** Left out when nothing can take its place any more. */
  onReplace: ((id: string) => void) | undefined;
  onGoOn: (id: string) => void;
}

/** What is left of a file that was somebody else's, until it is replaced or nobody misses it. */
export function NotTheirs(props: NotTheirsProps) {
  const { file, people, hasOthers, canAskForHelp, onReplace, onGoOn } = props;
  const { t } = useTranslation();
  const { id, key, size } = file;
  const name = nameOf(t, file);
  return (
    <li
      data-file={key}
      tabIndex={-1}
      className="grid gap-2 rounded-xl border border-line px-4 py-3"
    >
      <p>
        <bdi className="font-semibold">{name}</bdi> ({sizeOf(size)})
      </p>
      <p className="rounded-xl bg-needbg px-3 py-2 font-semibold text-need">
        {t('upload.notTheirs.removed')}
      </p>
      <p>
        {t(onReplace ? 'upload.notTheirs.text' : 'upload.notTheirs.textOver', {
          ...namesOf(people),
          file: name,
        })}
      </p>
      <div className="flex flex-wrap gap-x-6 gap-y-2" data-whose tabIndex={-1}>
        {onReplace && (
          <TextButton
            label={t('upload.another')}
            about={name}
            onClick={() => {
              onReplace(id);
            }}
          />
        )}
        {hasOthers && (
          <TextButton
            label={t('upload.without')}
            about={name}
            onClick={() => {
              onGoOn(id);
            }}
          />
        )}
      </div>
      {onReplace && (
        <p>{t(canAskForHelp ? 'upload.notTheirs.help' : 'upload.adding.phone', people.practice)}</p>
      )}
    </li>
  );
}

const OTHER_ANSWERS = ['NOT_A_PATIENT', 'PHONE_FIRST'] as const;

/** What an Old Practice can answer without a file, and how it does that. */
export interface OtherAnswers {
  answers: SentRequest['answers'];
  onAnswer: (kind: (typeof OTHER_ANSWERS)[number]) => void;
}

interface LastOneProps {
  people: People;
  others: OtherAnswers;
  /** Whether somebody here did it just now, or the page changed under them. */
  takesFocus: boolean;
  /** The place for another file. */
  children: ReactNode;
}

/** Every file was somebody else's. */
export function LastOne({ people, others, takesFocus, children }: LastOneProps) {
  const { t } = useTranslation();
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (takesFocus) {
      title.current?.focus();
    }
  }, [takesFocus]);
  const person = personOf(people);
  return (
    <>
      <h3 ref={title} tabIndex={-1} className="text-lg font-bold">
        {t('upload.notTheirs.last')}
      </h3>
      <p>{t('upload.notTheirs.search', person)}</p>
      {person.previous && <p>{t('upload.notTheirs.searchPrevious', person)}</p>}
      {children}
      {OTHER_ANSWERS.filter((kind) => others.answers.includes(kind)).map((kind) => (
        <TextButton
          key={kind}
          label={t(`link.answer.kind.${kind}`)}
          onClick={() => {
            others.onAnswer(kind);
          }}
        />
      ))}
    </>
  );
}

interface CancelProps {
  practice: SentRequest['practice'];
  /** How long what isn't sent is kept. */
  hours: number;
  /** Whether nothing can be added any more. */
  isTimeOver: boolean;
  onCancel: () => void;
  onClose: () => void;
}

/** What it means, before somebody stops what was sent. */
export function CancelSending({ practice, hours, isTimeOver, onCancel, onClose }: CancelProps) {
  const { t } = useTranslation();
  return (
    <Asking
      label={t('upload.cancel.open')}
      text={t(isTimeOver ? 'upload.cancel.textOver' : 'upload.cancel.text', {
        ...practice,
        count: hours,
      })}
      onClose={onClose}
    >
      <MainButton label={t('upload.cancel.open')} onClick={onCancel} />
    </Asking>
  );
}

interface AskingProps {
  label: string;
  text: string;
  onClose: () => void;
  /** The button that does it. */
  children: ReactNode;
}

function Asking({ label, text, onClose, children }: AskingProps) {
  const { t } = useTranslation();
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const shown = dialog.current;
    shown?.showModal();
    return () => {
      shown?.close();
    };
  }, []);
  return (
    <dialog
      ref={dialog}
      aria-labelledby={id}
      aria-describedby={`${id}-text`}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-3xl border border-line bg-paper p-6 text-ink backdrop:bg-sea"
    >
      <div className="grid gap-5">
        <h2 id={id} className="text-2xl font-bold">
          {label}
        </h2>
        <p id={`${id}-text`}>{text}</p>
        {children}
        <TextButton label={t('upload.cancel.back')} onClick={onClose} />
      </div>
    </dialog>
  );
}

interface RemoveSentProps {
  name: string;
  practice: SentRequest['practice'];
  onRemove: () => void;
  onClose: () => void;
}

/** Before a file that was sent is deleted. Nothing brings it back. */
export function RemoveSent({ name, practice, onRemove, onClose }: RemoveSentProps) {
  const { t } = useTranslation();
  return (
    <Asking
      label={t('upload.removeSent.ask', { file: name })}
      text={t('upload.removeSent.text', practice)}
      onClose={onClose}
    >
      <MainButton label={t('upload.removeSent.yes')} onClick={onRemove} />
    </Asking>
  );
}

/** Why an answer about whose a file is didn't count. What is wrong with the name stands there. */
export function ConfirmProblems({ view }: { view: UploadView }) {
  const { t } = useTranslation();
  const is = view.confirmProblem?.is;
  return (
    <Notice
      takesFocus={is === 'answered'}
      text={
        is === undefined || is === 'name-missing' || is === 'name-too-long'
          ? undefined
          : t(is === 'answered' ? 'upload.whose.answered' : `upload.asked.${is}`)
      }
    />
  );
}
