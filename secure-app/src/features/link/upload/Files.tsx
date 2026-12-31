import { useEffect, useId, useRef, useState, useSyncExternalStore, type DragEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { momentOf } from '../time';
import { SendForm } from './SendForm';
import { Sent } from './Sent';
import { sizeOf } from './size';
import type { NotAdded, ShownFile, UploadStore, UploadView } from './uploads';

interface FilesProps {
  store: UploadStore;
  practice: SentRequest['practice'];
}

/** Where an Old Practice adds its files and sends them, or what it sent. */
export function Files({ store, practice }: FilesProps) {
  const { t } = useTranslation();
  const view = useSyncExternalStore(store.subscribe, store.now);
  const { known } = view;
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
      <Sent
        sent={known.sent}
        files={known.files}
        notSent={view.notSent}
        practice={practice}
        isNews={view.justSent}
      />
    );
  }
  if (!known.open) {
    return <p>{t('upload.closed', practice)}</p>;
  }
  return (
    <>
      <Adding view={view} store={store} limits={known.limits} practice={practice} />
      <SendForm view={view} store={store} practice={practice} />
    </>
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

interface AddingProps extends FilesProps {
  view: UploadView;
  limits: Limits;
}

function Adding({ view, store, limits, practice }: AddingProps) {
  const { t } = useTranslation();
  const { files, notAdded } = view;
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const section = useRef<HTMLDivElement>(null);
  const [isOver, setIsOver] = useState(false);
  useNothingElseTakesFiles();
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
  return (
    <div ref={section} className="grid gap-3">
      {files.length > 0 && (
        <ul aria-label={t('upload.files')} className="grid gap-3">
          {files.map((file) => (
            <OneFile
              key={file.key}
              file={file}
              store={store}
              practice={practice}
              onRemove={remove}
            />
          ))}
        </ul>
      )}
      <p aria-live="polite" className={files.length > 0 ? undefined : 'sr-only'}>
        {files.length > 0 &&
          t('upload.count', {
            count: files.length,
            arrived: files.filter(({ state }) => state === 'arrived').length,
          })}
      </p>
      {files.length > 0 && <p>{t('upload.notYet', { count: limits.unsentHours })}</p>}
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
        {files.length === 0 && <p className="font-semibold">{t('upload.drop')}</p>}
        <p id={`${id}-kinds`}>
          {t('upload.limits', {
            endings: list.format(limits.endings.map((ending) => ending.toUpperCase())),
            size: sizeOf(limits.size),
            most: limits.files,
          })}
        </p>
        <MainButton
          label={t(files.length === 0 ? 'upload.choose' : 'upload.more')}
          busy={view.sending}
          onClick={() => input.current?.click()}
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
            store.choose(Array.from(target.files ?? [], (file) => ({ file, isFolder: false })));
            // So that the same file can be chosen again.
            target.value = '';
          }}
        />
      </div>
    </div>
  );
}

interface OneFileProps extends FilesProps {
  file: ShownFile;
  onRemove: (key: string) => void;
}

function OneFile({ file, store, practice, onRemove }: OneFileProps) {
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
