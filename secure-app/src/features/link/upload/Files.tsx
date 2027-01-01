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
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { momentOf } from '../time';
import { Incomplete, LeaveOut, News, OneRefused } from './Refused';
import { SendForm } from './SendForm';
import { Sent } from './Sent';
import { sizeOf } from './size';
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
  practice: SentRequest['practice'];
}

/** Where an Old Practice adds its files and sends them, or what it sent. */
export function Files({ store, practice }: FilesProps) {
  const { t } = useTranslation();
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
      <>
        <News news={view.news} />
        <Sent
          sent={known.sent}
          answerBy={known.answerBy}
          endings={known.limits.endings}
          view={view}
          store={store}
          practice={practice}
        />
      </>
    );
  }
  if (!known.open) {
    return <p>{t('upload.closed', practice)}</p>;
  }
  const returned = known.returned === 'REPLACING' ? undefined : known.returned;
  return (
    <div ref={draft} className="contents">
      <News news={view.news} />
      {returned && view.files.length === 0 && (
        <Notice takesFocus={view.cameBack} text={t(`upload.returned.${returned}`)} />
      )}
      <Notice
        takesFocus
        text={view.problems.includes('taken-back') ? t('upload.problem.taken-back') : undefined}
      />
      {returned && view.refused.some(({ leftOut }) => !leftOut) && (
        <p>{t('upload.returned.each')}</p>
      )}
      <Adding
        view={view}
        store={store}
        limits={known.limits}
        keptUntil={known.keptUntil}
        practice={practice}
      />
      <Incomplete
        files={view.refused.filter(({ leftOut }) => leftOut)}
        practice={practice}
        time={view.leftOut}
      />
      <SendForm view={view} store={store} practice={practice} />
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
}

function Adding({ view, store, limits, keptUntil, practice }: AddingProps) {
  const { t } = useTranslation();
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
  const [isOver, setIsOver] = useState(false);
  useNothingElseTakesFiles();
  const focused = useKeptFocus(section, refused);
  if (limits.endings.length === 0) {
    return <p>{t('upload.noKinds', practice)}</p>;
  }
  const isSending = files.some(({ state }) => state === 'sending');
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
  return (
    <div ref={section} className="grid gap-3" onFocus={focused}>
      {shown.length > 0 && (
        <ul aria-label={t('upload.files')} className="grid gap-3">
          {shown.map((file) =>
            'why' in file ? (
              <OneRefused
                key={file.key}
                file={file}
                endings={limits.endings}
                hasOthers={files.length > 0}
                onReplace={open}
                onLeaveOut={setLeaving}
              />
            ) : (
              <OneFile
                key={file.key}
                file={file}
                store={store}
                practice={practice}
                isAsked={refused.length > 0}
                onRemove={remove}
              />
            ),
          )}
        </ul>
      )}
      {leaving && (
        <LeaveOut
          files={[leaving]}
          practice={practice}
          onReplace={() => {
            setLeaving(undefined);
            open(leaving.id);
          }}
          onLeaveOut={() => {
            setLeaving(undefined);
            store.leaveOut(leaving.id);
          }}
          onClose={() => {
            setLeaving(undefined);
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
      {files.length > 0 && (
        <p>
          {keptUntil
            ? t('upload.notYetUntil', { time: momentOf(keptUntil) })
            : t('upload.notYet', { count: limits.unsentHours })}
        </p>
      )}
      <Notice text={view.waiting ? t('upload.waiting') : undefined} />
      {isSending && <p>{t('upload.keepOpen')}</p>}
      <NotAddedOnes notAdded={notAdded} limits={limits} practice={practice} />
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
        {shown.length === 0 && <p className="font-semibold">{t('upload.drop')}</p>}
        <p id={`${id}-kinds`}>
          {t('upload.limits', {
            endings: list.format(limits.endings.map((ending) => ending.toUpperCase())),
            size: sizeOf(limits.size),
            most: limits.files,
          })}
        </p>
        <MainButton
          label={t(shown.length === 0 ? 'upload.choose' : 'upload.more')}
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
  /** Whether somebody must decide about another one, so that there is something to do. */
  isAsked: boolean;
  onRemove: (key: string) => void;
}

function OneFile({ file, store, practice, isAsked, onRemove }: OneFileProps) {
  const { t } = useTranslation();
  const { key, name, size, sent, state } = file;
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
          : t(`upload.state.${state}`, practice)}
      </p>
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
  limits,
  practice,
}: {
  notAdded: NotAdded[];
  limits: Limits;
  practice: SentRequest['practice'];
}) {
  const { t } = useTranslation();
  return (
    <div
      role="alert"
      className={notAdded.length > 0 ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
    >
      {notAdded.length > 0 && (
        <ul className="grid gap-2">
          {notAdded.map(({ name, why, nextAt }, i) => (
            <li key={i}>
              {t(`upload.not.${why}`, {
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
