import {
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type DragEvent,
  type FocusEvent,
  type RefObject,
} from 'react';
import { flushSync } from 'react-dom';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { momentOf } from '../time';
import { Incomplete, LeaveOut, News, OneRefused } from './Refused';
import { RemoveForGood } from './RemoveForGood';
import { SendForm, useSendLabel } from './SendForm';
import { Sent } from './Sent';
import { resultOf, type People } from './result';
import { sizeOf } from './size';
import { ConfirmProblems, LastOne, NotTheirs, Whose, type OtherAnswers } from './Whose';
import {
  isArrived,
  type NotAdded,
  type ShownFile,
  type ShownRefusal,
  type UploadStore,
  type UploadView,
} from './uploads';

interface FilesProps {
  store: UploadStore;
  people: People;
}

interface AllFilesProps extends FilesProps {
  /** Something was missing, so it isn't asked for the whole record now. */
  isForMore?: boolean;
  others: OtherAnswers;
}

/** Where an Old Practice adds its files and sends them, or what it sent. */
export function Files({ store, people, isForMore = false, others }: AllFilesProps) {
  const { t } = useTranslation();
  const { practice } = people;
  const view = useSyncExternalStore(store.subscribe, store.now);
  const { known } = view;
  const draft = useRef<HTMLDivElement>(null);
  const tookBack = useRef(view.tookBack);
  useEffect(() => {
    if (view.tookBack !== tookBack.current) {
      tookBack.current = view.tookBack;
      // Whoever wants to replace a refused file goes on at the first one.
      const first =
        draft.current?.querySelector<HTMLElement>('[data-file][tabindex]') ??
        draft.current?.querySelector<HTMLElement>('[data-choose] button');
      first?.focus();
    }
  }, [view.tookBack]);
  const turnedTo = useRef(view.turnedTo);
  useEffect(() => {
    if (view.turnedTo !== turnedTo.current) {
      turnedTo.current = view.turnedTo;
      // What was pressed is gone. At the same file there is what can be done now. Whoever went on
      // to something else while the answer was on its way stays there.
      const files = draft.current?.querySelectorAll<HTMLElement>('[data-file]') ?? [];
      const at = [...files].find(({ dataset }) => dataset.file === view.turnedTo?.key);
      const now = document.activeElement;
      if (now && now !== document.body && !at?.contains(now)) {
        return;
      }
      const place = at?.querySelector<HTMLElement>('[data-whose]');
      (place?.querySelector<HTMLElement>(':scope > button') ?? place)?.focus();
    }
  }, [view.turnedTo]);
  if (known === 'loading') {
    return <p>{t('upload.loading')}</p>;
  }
  if (known === 'failed' || known === 'too-busy') {
    return (
      <>
        <Notice text={t(`upload.${known}`)} />
        <TextButton label={t('link.opening.again')} onClick={store.lookAgain} />
      </>
    );
  }
  if (known === 'off') {
    return <p>{t('link.request.phone', practice)}</p>;
  }
  if (known.sent) {
    return (
      <div ref={draft} className="contents">
        <News news={view.news} people={people} />
        <Sent
          sent={known.sent}
          answerBy={known.answerBy}
          limits={known.limits}
          isTimeOver={known.timeOver}
          view={view}
          store={store}
          people={people}
          isForMore={isForMore}
          isAdding={known.adding !== undefined}
        />
      </div>
    );
  }
  if (!known.open) {
    return <p>{t('upload.closed', practice)}</p>;
  }
  const returned =
    known.returned === 'REPLACING' ||
    known.returned === 'NOT_THEIRS' ||
    known.returned === 'CANCELLED'
      ? undefined
      : known.returned;
  const stopped = (['taken-back', 'cancelled'] as const).find((one) => view.problems.includes(one));
  const open = view.refused.filter(({ leftOut }) => !leftOut);
  const isNoneLeft =
    view.files.length === 0 && open.length > 0 && open.every(({ why }) => why === 'NOT_THEIRS');
  return (
    <div ref={draft} className="contents">
      <News news={view.news} people={people} />
      {returned && view.files.length === 0 && (
        <Notice takesFocus={view.cameBack} text={t(`upload.returned.${returned}`)} />
      )}
      <Notice takesFocus text={stopped && t(`upload.problem.${stopped}`)} />
      {returned && !known.timeOver && open.length > 0 && <p>{t('upload.returned.each')}</p>}
      <ConfirmProblems view={view} />
      <Adding
        view={view}
        store={store}
        limits={known.limits}
        keptUntil={known.keptUntil}
        isTimeOver={known.timeOver}
        people={people}
        others={isNoneLeft && !known.timeOver ? others : undefined}
      />
      <Incomplete
        files={view.refused.filter(({ leftOut }) => leftOut)}
        practice={practice}
        time={view.leftOut}
        isTimeOver={known.timeOver}
      />
      {!isNoneLeft && <SendForm {...{ view, store, people, isForMore }} />}
    </div>
  );
}

type Limits = Exclude<UploadView['known'], string>['limits'];

/** A folder looks like an empty file. Only what is dropped says what it is. */
const dropped = ({ dataTransfer }: DragEvent) =>
  Array.from(dataTransfer.items).flatMap((item) => {
    const isFolder = item.webkitGetAsEntry()?.isDirectory === true;
    const file = item.getAsFile();
    return file ? [{ file, isFolder }] : [];
  });

/** Beside the place for them, a browser would open the file and leave the page. */
function useNothingElseTakesFiles() {
  useEffect(() => {
    const refuse = (event: globalThis.DragEvent) => {
      if (!event.defaultPrevented) {
        event.preventDefault();
        if (event.dataTransfer) {
          event.dataTransfer.dropEffect = 'none';
        }
      }
    };
    window.addEventListener('dragover', refuse);
    window.addEventListener('drop', refuse);
    return () => {
      window.removeEventListener('dragover', refuse);
      window.removeEventListener('drop', refuse);
    };
  }, []);
}

/** A refused file stays where it was, among those that were added before and after it. */
function inOrder(files: ShownFile[], refused: ShownRefusal[]) {
  const all: (ShownFile | ShownRefusal)[] = [...files];
  refused.forEach((one) => {
    // The IDs are in the order of time. One without an ID is newer than all of them.
    const at = all.findIndex(({ id }) => id === undefined || id > one.id);
    all.splice(at < 0 ? all.length : at, 0, one);
  });
  return all;
}

interface AddingProps extends FilesProps {
  view: UploadView;
  limits: Limits;
  keptUntil: string | undefined;
  /** Left out unless every file was somebody else's. */
  others: OtherAnswers | undefined;
  /** Whether only what is there can be finished. */
  isTimeOver: boolean;
}

function Adding(props: AddingProps) {
  const { view, store, limits, keptUntil, people, others, isTimeOver } = props;
  const { t } = useTranslation();
  const { practice } = people;
  const { files, notAdded } = view;
  const refused = view.refused.filter(({ leftOut }) => !leftOut);
  const shown = inOrder(files, refused);
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const section = useRef<HTMLDivElement>(null);
  /** The refused file that the next choice takes the place of. */
  const replaced = useRef<string>(undefined);
  const [leaving, setLeaving] = useState<ShownRefusal>();
  if (leaving && !refused.some(({ id }) => id === leaving.id)) {
    // Somebody else decided it. When it is asked again, that opens nothing by itself.
    setLeaving(undefined);
  }
  const [removing, setRemoving] = useState<ShownFile>();
  if (removing && !files.some(({ key }) => key === removing.key)) {
    setRemoving(undefined);
  }
  const [isOver, setIsOver] = useState(false);
  useNothingElseTakesFiles();
  const focused = useKeptFocus(section, refused);
  const button = useSendLabel(view);
  if (limits.endings.length === 0) {
    return <p>{t('upload.noKinds', practice)}</p>;
  }
  const isSending = files.some(({ state }) => state === 'sending');
  const missing = typeof view.known === 'string' ? undefined : view.known.adding?.missing.length;
  const isMissing = missing !== undefined;
  /** After the time of the Request, only the rest of a file can come that was begun before. */
  const canChoose =
    !isTimeOver || files.some(({ state }) => state === 'unfinished' || state === 'changed');
  const list = new Intl.ListFormat('en-AU', { type: 'disjunction' });
  /** The keyboard goes on at the next file, or at the button for another one. */
  function remove(key: string) {
    const all = [...(section.current?.querySelectorAll<HTMLElement>('[data-file]') ?? [])];
    const at = all.findIndex(({ dataset }) => dataset.file === key);
    const next = all[at + 1]?.querySelector('button:last-of-type') ?? null;
    store.remove(key);
    const button = next ?? section.current?.querySelector('[data-choose] button');
    if (button instanceof HTMLElement) {
      button.focus();
    }
  }
  function open(instead?: string) {
    if (!view.sending) {
      replaced.current = instead;
      input.current?.click();
    }
  }
  const isFirst = shown.length === 0;
  const place = (
    <div
      data-choose
      onDragOver={(event) => {
        event.preventDefault();
        setIsOver(true);
      }}
      onDragLeave={() => {
        setIsOver(false);
      }}
      onDrop={(event) => {
        event.preventDefault();
        setIsOver(false);
        store.choose(dropped(event));
      }}
      className={`grid gap-3 rounded-xl border-2 border-dashed p-4 ${isOver ? 'border-act' : 'border-soft'}`}
    >
      {isFirst && (
        <p className="font-semibold">
          {isMissing ? t('upload.adding.drop', { count: missing }) : t('upload.drop')}
        </p>
      )}
      {!isTimeOver && (
        <p id={`${id}-kinds`}>
          {t('upload.limits', {
            endings: list.format(limits.endings.map((ending) => ending.toUpperCase())),
            size: sizeOf(limits.size),
            most: limits.files,
          })}
        </p>
      )}
      <MainButton
        label={t(
          isTimeOver
            ? 'upload.same'
            : others
              ? 'upload.another'
              : isFirst
                ? 'upload.choose'
                : 'upload.more',
        )}
        busy={view.sending}
        onClick={() => {
          open();
        }}
      />
      {/* The button opens it, so it isn't a second place for the keyboard. */}
      <input
        ref={input}
        type="file"
        multiple
        className="hidden"
        aria-label={t('upload.choose')}
        accept={limits.endings.map((ending) => `.${ending}`).join(',')}
        onChange={({ target }) => {
          store.choose(
            Array.from(target.files ?? [], (file) => ({ file, isFolder: false })),
            replaced.current,
          );
          replaced.current = undefined;
          // So that the same file can be chosen again.
          target.value = '';
        }}
      />
    </div>
  );
  if (others) {
    return (
      <div ref={section} className="grid gap-3">
        <NotAddedOnes notAdded={notAdded} files={files} limits={limits} practice={practice} />
        <LastOne
          people={people}
          others={others}
          takesFocus={view.cameBack || refused.some(({ key }) => key === view.turnedTo?.key)}
        >
          {place}
        </LastOne>
      </div>
    );
  }
  return (
    <div ref={section} className="grid gap-3" onFocus={focused}>
      <Notice
        text={
          isTimeOver && keptUntil ? t('upload.timeOver', { time: momentOf(keptUntil) }) : undefined
        }
      />
      {shown.length > 0 && (
        <ul aria-label={t('upload.files')} className="grid gap-3">
          {shown.map((file) =>
            'why' in file ? (
              file.why === 'NOT_THEIRS' ? (
                <NotTheirs
                  key={file.key}
                  file={file}
                  people={people}
                  hasOthers={files.length > 0}
                  canAskForHelp={!isMissing}
                  onReplace={isTimeOver ? undefined : open}
                  onGoOn={store.leaveOut}
                />
              ) : (
                <OneRefused
                  key={file.key}
                  file={file}
                  endings={limits.endings}
                  people={people}
                  hasOthers={files.length > 0}
                  onReplace={isTimeOver ? undefined : open}
                  onLeaveOut={setLeaving}
                />
              )
            ) : (
              <OneFile
                key={file.key}
                file={file}
                view={view}
                store={store}
                people={people}
                isAsked={refused.length > 0}
                isTimeOver={isTimeOver}
                onRemove={(key) => {
                  if (isTimeOver) {
                    setRemoving(file);
                  } else {
                    remove(key);
                  }
                }}
              />
            ),
          )}
        </ul>
      )}
      {leaving && (
        <LeaveOut
          files={[leaving]}
          practice={practice}
          onReplace={
            isTimeOver
              ? undefined
              : () => {
                  setLeaving(undefined);
                  open(leaving.id);
                }
          }
          onLeaveOut={() => {
            setLeaving(undefined);
            store.leaveOut(leaving.id);
          }}
          onClose={() => {
            setLeaving(undefined);
          }}
        />
      )}
      {removing && (
        <RemoveForGood
          name={removing.name}
          isLast={files.length === 1}
          onRemove={() => {
            // First the dialog gives the keyboard back, and then that goes on at the next file.
            flushSync(() => {
              setRemoving(undefined);
            });
            remove(removing.key);
          }}
          onClose={() => {
            setRemoving(undefined);
          }}
        />
      )}
      <p aria-live="polite" className={files.length > 0 ? undefined : 'sr-only'}>
        {files.length > 0 &&
          t('upload.count', {
            count: files.length,
            arrived: files.filter(isArrived).length,
          })}
      </p>
      {files.length > 0 && !isTimeOver && (
        <p>
          {keptUntil
            ? t('upload.notYetUntil', { button, time: momentOf(keptUntil) })
            : t('upload.notYet', { button, count: limits.unsentHours })}
        </p>
      )}
      <Notice text={view.waiting ? t('upload.waiting') : undefined} />
      {isSending && <p>{t('upload.keepOpen')}</p>}
      <NotAddedOnes notAdded={notAdded} files={files} limits={limits} practice={practice} />
      {canChoose && place}
    </div>
  );
}

/**
 * A file that is refused loses its button. When the keyboard was on that one, it goes on at the
 * same file, and not at the top of the page.
 *
 * @returns what must hear where the keyboard is
 */
function useKeptFocus(section: RefObject<HTMLElement | null>, refused: ShownRefusal[]) {
  const last = useRef<string>(undefined);
  useLayoutEffect(() => {
    if (
      document.activeElement === document.body &&
      refused.some(({ key }) => key === last.current)
    ) {
      const all = section.current?.querySelectorAll<HTMLElement>('[data-file]') ?? [];
      [...all].find(({ dataset }) => dataset.file === last.current)?.focus();
    }
  });
  return ({ target }: FocusEvent<HTMLElement>) => {
    last.current = target.closest<HTMLElement>('[data-file]')?.dataset.file;
  };
}

interface OneFileProps extends FilesProps {
  file: ShownFile;
  view: UploadView;
  /** Whether somebody must decide about another one, so that there is something to do. */
  isAsked: boolean;
  isTimeOver: boolean;
  onRemove: (key: string) => void;
}

function OneFile(props: OneFileProps) {
  const { file, view, store, people, isAsked, isTimeOver, onRemove } = props;
  const { t } = useTranslation();
  const { key, name, size, sent, state, compared } = file;
  // Never "100%" while something is missing.
  const percent = Math.min(99, Math.floor((sent / size) * 100));
  return (
    <li data-file={key} className="grid gap-2 rounded-xl border border-line px-4 py-3">
      <p>
        <bdi className="font-semibold">{name}</bdi> ({sizeOf(size)})
      </p>
      <p>
        {state === 'sending'
          ? t('upload.state.sending', { percent })
          : t(
              state === 'changed' && isTimeOver
                ? 'upload.state.changedOver'
                : `upload.state.${state === 'question' || state === 'confirmed' ? 'passed' : state}`,
              people.practice,
            )}
      </p>
      {state === 'passed' && compared && <p>{resultOf(t, name, compared, people)}</p>}
      <Whose file={file} view={view} store={store} people={people} />
      {file.isLate && <p>{t(isAsked ? 'upload.lateOnly' : 'upload.late')}</p>}
      {state === 'sending' && (
        <progress
          aria-label={t('upload.progress', { file: name })}
          max={100}
          value={percent}
          className="h-3 w-full accent-act"
        />
      )}
      <div className="flex flex-wrap gap-x-6 gap-y-2">
        {state === 'failed' && (
          <TextButton
            label={t('upload.again', { file: name })}
            onClick={() => {
              store.tryAgain(key);
            }}
          />
        )}
        <TextButton
          label={t('upload.remove', { file: name })}
          busy={state === 'removing'}
          onClick={() => {
            onRemove(key);
          }}
        />
      </div>
    </li>
  );
}

/** What was chosen and isn't sent, each with its reason. The others go on. */
function NotAddedOnes({
  notAdded,
  files,
  limits,
  practice,
}: {
  notAdded: NotAdded[];
  files: ShownFile[];
  limits: Limits;
  practice: SentRequest['practice'];
}) {
  const { t } = useTranslation();
  /** Whether anything is there but the file of this ID, which waits for its rest. */
  const hasOthers = (id: string | undefined) => files.some((file) => file.id !== id);
  return (
    <div
      role="alert"
      className={notAdded.length > 0 ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
    >
      {notAdded.length > 0 && (
        <ul className="grid gap-2">
          {notAdded.map(({ name, why, nextAt, id }, i) => (
            <li key={i}>
              {t(`upload.not.${why === 'TIME_OVER' && !hasOthers(id) ? 'TIME_OVER_ALONE' : why}`, {
                ...practice,
                file: name,
                size: sizeOf(limits.size),
                most: limits.files,
                time: nextAt === undefined ? '' : momentOf(nextAt),
              })}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
