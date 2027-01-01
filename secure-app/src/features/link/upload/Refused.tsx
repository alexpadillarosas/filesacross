import { useEffect, useId, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import type { RefusedFile, RefusedWhy, UploadedFiles } from '../../../api/uploads';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { isPdf, nameOf, namesOf, resultOf, type People, type Words } from './result';
import { sizeOf } from './size';
import type { CheckNews, ShownRefusal } from './uploads';

type Endings = UploadedFiles['limits']['endings'];

const isXml = (name: string) => name.toLowerCase().endsWith('.xml');
const isZip = (name: string) => name.toLowerCase().endsWith('.zip');

/** What a Mac adds to a ZIP, and shows to nobody. */
const isOfMac = (inner: string) => /(?:^|\/)(?:__MACOSX\/|\._[^/]*$|\.DS_Store$)/.test(inner);

/** Why it wasn't accepted, in one line. */
export function reasonOf(
  t: Words,
  {
    name = '',
    why,
    inner,
  }: { name?: string | undefined; why: RefusedWhy; inner?: string | undefined },
) {
  if (why !== 'PASSWORD') {
    return t(`upload.refused.${why}`);
  }
  if (inner || isXml(name)) {
    return t('upload.refused.PASSWORD_INSIDE');
  }
  return t(isPdf(name) ? 'upload.refused.PASSWORD_PDF' : 'upload.refused.PASSWORD_ZIP');
}

/** What helps. */
export function helpFor(
  t: Words,
  { name = '', why, inner }: RefusedFile,
  endings: Endings,
  people: People,
) {
  if (inner) {
    if (isPdf(name)) {
      return t('upload.help.IN_PDF', { inner });
    }
    if (isXml(name)) {
      return t('upload.help.IN_XML', { inner });
    }
    return isOfMac(inner) ? t('upload.help.OF_MAC') : t('upload.help.IN_ZIP', { inner });
  }
  if (why === 'PASSWORD') {
    if (isXml(name)) {
      return t('upload.help.PASSWORD_XML');
    }
    return t(isPdf(name) ? 'upload.help.PASSWORD_PDF' : 'upload.help.PASSWORD_ZIP');
  }
  if (why === 'TOO_MUCH' && !isZip(name)) {
    return t('upload.help.TOO_MUCH_ALONE');
  }
  // The file itself is of a kind that is taken, so this is about something in it without a name.
  if (why === 'NOT_ACCEPTED' && isPdf(name)) {
    return t('upload.help.NOT_ACCEPTED_PDF');
  }
  if (why === 'NOT_ACCEPTED' && isXml(name)) {
    return t('upload.help.NOT_ACCEPTED_XML');
  }
  if (why === 'NOT_THEIRS') {
    // It says itself what happened, and there is nothing to repair.
    return '';
  }
  const list = new Intl.ListFormat('en-AU');
  return t(`upload.help.${why}`, {
    ...namesOf(people),
    endings: list.format(endings.map((ending) => ending.toUpperCase())),
  });
}

interface OneRefusedProps {
  file: ShownRefusal;
  endings: Endings;
  people: People;
  /** Whether another file would be left to send. */
  hasOthers: boolean;
  onReplace: (id: string) => void;
  onLeaveOut: (file: ShownRefusal) => void;
}

/** A file that wasn't accepted, until somebody replaces it or leaves it out. */
export function OneRefused({
  file,
  endings,
  people,
  hasOthers,
  onReplace,
  onLeaveOut,
}: OneRefusedProps) {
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
      <p className="rounded-xl bg-needbg px-3 py-2 font-semibold text-need">{reasonOf(t, file)}</p>
      <p>{helpFor(t, file, endings, people)}</p>
      <div className="flex flex-wrap gap-x-6 gap-y-2">
        <TextButton
          label={t('upload.another')}
          about={name}
          onClick={() => {
            onReplace(id);
          }}
        />
        {hasOthers && (
          <TextButton
            label={t('upload.without')}
            about={name}
            onClick={() => {
              onLeaveOut(file);
            }}
          />
        )}
      </div>
    </li>
  );
}

interface LeaveOutProps {
  files: ShownRefusal[];
  /** Whether the others were sent already, so that they go on at once. */
  isSent?: boolean;
  practice: SentRequest['practice'];
  onReplace: () => void;
  onLeaveOut: () => void;
  onClose: () => void;
}

/** What it means to go on without a file, before somebody decides it. */
export function LeaveOut({
  files,
  isSent = false,
  practice,
  onReplace,
  onLeaveOut,
  onClose,
}: LeaveOutProps) {
  const { t } = useTranslation();
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const shown = dialog.current;
    // Closing gives the focus back to where it was, but only while the dialog is still on the page.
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
          {t('upload.leaveOut.title')}
        </h2>
        <p id={`${id}-text`}>
          {t('upload.leaveOut.text', {
            count: files.length,
            files: new Intl.ListFormat('en-AU').format(files.map((file) => nameOf(t, file))),
            practice: practice.name,
          })}
        </p>
        <MainButton
          label={t(isSent ? 'upload.asked.replace' : 'upload.another')}
          onClick={onReplace}
        />
        <TextButton
          label={t(isSent ? 'upload.asked.sendOthers' : 'upload.leaveOut.yes')}
          onClick={onLeaveOut}
        />
        <TextButton label={t('upload.leaveOut.back')} onClick={onClose} />
      </div>
    </dialog>
  );
}

interface IncompleteProps {
  /** Those that were left out. */
  files: RefusedFile[];
  practice: SentRequest['practice'];
  /** Another number means that somebody left one out just now, and the keyboard goes on here. */
  time: number;
}

/** Beside the button that sends the others. */
export function Incomplete({ files, practice, time }: IncompleteProps) {
  const { t } = useTranslation();
  const place = useRef<HTMLDivElement>(null);
  const before = useRef(time);
  useEffect(() => {
    if (time !== before.current) {
      before.current = time;
      place.current?.focus();
    }
  }, [time]);
  return (
    <div
      ref={place}
      tabIndex={-1}
      className={
        files.length > 0 ? 'grid gap-2 rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'
      }
    >
      {files.length > 0 && <p className="font-semibold">{t('upload.incomplete.about')}</p>}
      {files.map((file) => (
        <p key={file.id}>
          {t(
            file.why === 'PASSWORD' && !file.inner
              ? 'upload.incomplete.PASSWORD'
              : 'upload.incomplete.text',
            { file: nameOf(t, file), practice: practice.name },
          )}
        </p>
      ))}
    </div>
  );
}

/** Says each result once, to those who hear the page. The others see it at the file. */
export function News({ news, people }: { news: CheckNews[]; people: People }) {
  const { t } = useTranslation();
  return (
    <p aria-live="polite" className="sr-only">
      {news
        .map(({ name, why, inner, compared }) =>
          t('upload.news', {
            file: nameOf(t, { name }),
            result: why
              ? reasonOf(t, { name, why, inner })
              : compared && resultOf(t, name ?? '', compared, people),
          }),
        )
        .join(' ')}
    </p>
  );
}
