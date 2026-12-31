import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  addNote,
  deleteNote,
  earlierNotes,
  LONGEST_NOTE,
  type AddNoteResult,
  type DeleteNoteResult,
  type RequestNote,
} from '../../api/notes';
import type { OpenedBy, OpenedRequest } from '../../api/requests';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { forgetNote, keepNote, keptNote, type Press } from './keptNote';
import { PartsEnd } from './PartsEnd';
import { partOf, useParts } from './useParts';
import type { Reload } from './WhoSigned';

interface NotesPartProps {
  practice: string;
  page: OpenedBy;
  /** As it was opened, with the newest notes. */
  request: OpenedRequest;
  isPracticeAdmin: boolean;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

/** What the people of the practice wrote about a Request, and a box for more. */
export function NotesPart(props: NotesPartProps) {
  const { reload } = props;
  const { t, i18n } = useTranslation();
  const [done, setDone] = useState<'add' | 'delete'>();
  /** They are gone at once, also when the page can't be loaded again. */
  const [deleted, setDeleted] = useState<readonly string[]>([]);
  /** Nobody knows whether this one is deleted. */
  const [unsure, setUnsure] = useState<string>();
  /**
   * The page is loaded again because of a note. When another part wanted that, it says itself that it
   * failed. This one goes on saying it until it is loaded, whatever somebody does meanwhile.
   */
  const [isAsking, setAsking] = useState(false);
  if (isAsking && !reload) {
    setAsking(false);
  }
  const { onChanged: loadAgain } = props;
  const onChanged = useCallback(() => {
    setAsking(true);
    loadAgain();
  }, [loadAgain]);
  const onDeleted = useCallback(
    (note: string) => {
      setDeleted((before) => [...before, note]);
      setDone('delete');
      onChanged();
    },
    [onChanged],
  );
  const onBegin = useCallback(() => {
    setDone(undefined);
    setUnsure(undefined);
  }, []);
  const onGone = useCallback(() => {
    setUnsure(undefined);
    setDone('delete');
  }, []);
  return (
    <section className="grid gap-3">
      <h2 className="text-lg font-bold">{t('note.title')}</h2>
      <p className="text-soft">
        {t('note.help', { most: LONGEST_NOTE.toLocaleString(i18n.language) })}
      </p>
      <NewNote
        {...props}
        onChanged={onChanged}
        onBegin={onBegin}
        onSaved={() => {
          setDone('add');
          onChanged();
        }}
      />
      {/* The button of a deleted note is gone, and the one that saves stays. */}
      <News takesFocus={done === 'delete'} text={done && t(`note.done.${done}`)} />
      {isAsking && reload === 'failed' && (
        <>
          <Problem text={t('note.notLoaded')} />
          <TextButton label={t('note.again')} onClick={onChanged} />
        </>
      )}
      <NoteList
        {...props}
        onChanged={onChanged}
        deleted={deleted}
        unsure={unsure}
        onBegin={onBegin}
        onDeleted={onDeleted}
        onUnsure={setUnsure}
        onGone={onGone}
      />
    </section>
  );
}

type NotSaved = Exclude<AddNoteResult, { result: 'done' }> | { result: 'failed' };

interface NewNoteProps extends NotesPartProps {
  onBegin: () => void;
  onSaved: () => void;
}

/** The server treats blanks around a text as if they weren't there. */
const keyOf = (text: string) => text.trim();

/** What an earlier try may have saved can't be called "not saved" by the next one. */
const MAYBE_SAVED: readonly NotSaved['result'][] = [
  'failed',
  'session-changed',
  'temporarily-unavailable',
  'practice-suspended',
];

/** What was typed stays there until it is saved, also when somebody leaves the page meanwhile. */
function NewNote(props: NewNoteProps) {
  const { practice, page, request, onBegin, onSaved, onChanged, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('note.limit');
  const whose = [practice, page.openedBy, request.id] as const;
  const [start] = useState(() => keptNote(...whose));
  const [text, setText] = useState(start?.text ?? '');
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<NotSaved | undefined>(
    start?.refused && { result: start.refused },
  );
  /** Stays until the next try, also under another text. */
  const [isUnclear, setUnclear] = useState(start?.isUnclear ?? false);
  const presses = useRef(start?.presses ?? new Map<string, Press>());

  const keep = (now: string, unclear: boolean, refused?: 'session-changed' | 'failed') => {
    keepNote(...whose, { text: now, presses: presses.current, isUnclear: unclear, refused });
  };

  function change(now: string) {
    setText(now);
    onBegin();
    if (now !== text) {
      // No message stands under a text that it isn't about.
      setProblem(undefined);
      keep(now, isUnclear);
    }
  }

  async function save() {
    const key = keyOf(text);
    const press = presses.current.get(key) ?? { id: crypto.randomUUID(), isUnclear: false };
    const wasUnclear = press.isUnclear;
    // Until there is an answer, for whoever leaves this page and comes back.
    presses.current.set(key, { ...press, isUnclear: true });
    keep(text, true);
    setBusy(true);
    setProblem(undefined);
    setUnclear(false);
    onBegin();
    const answer = await addNote(practice, request.id, page.openedBy, text, press.id).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(false);
    // Somebody can have come back to the page meanwhile and gone on, or signed out.
    const isStillKept = keptNote(...whose)?.text === text;
    if (answer.result === 'done') {
      presses.current.delete(key);
      if (isStillKept) {
        forgetNote(...whose);
      }
      setText('');
      onSaved();
      return;
    }
    const maybeSaved =
      answer.result === 'failed' || (wasUnclear && MAYBE_SAVED.includes(answer.result));
    if (answer.result === 'note-deleted') {
      // Whoever saves it again wants another one.
      presses.current.delete(key);
    } else {
      presses.current.set(key, { ...press, isUnclear: maybeSaved });
    }
    const shown: NotSaved = maybeSaved ? { result: 'failed' } : answer;
    const isRefused = answer.result === 'session-changed';
    if (isStillKept) {
      keep(text, maybeSaved, isRefused ? (maybeSaved ? 'failed' : 'session-changed') : undefined);
    }
    setProblem(shown);
    setUnclear(maybeSaved);
    if (isRefused) {
      onSessionChanged();
    } else if (maybeSaved) {
      // The list says whether it is there.
      onChanged();
    }
  }

  const wrong =
    problem?.result === 'wrong'
      ? t(`note.wrong.${problem.why}`, { most: problem.most.toLocaleString(i18n.language) })
      : undefined;
  const refused =
    !problem || problem.result === 'wrong'
      ? undefined
      : problem.result === 'limit'
        ? limitText(problem)
        : t(`note.refused.add.${problem.result}`);
  return (
    <form
      noValidate
      className="grid gap-3"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void save();
        }
      }}
    >
      <TextArea
        label={t('note.box')}
        help={t('note.warning')}
        value={text}
        // "keptNote" has it.
        kept={text}
        readOnly={busy}
        startsWithFocus={false}
        dir="auto"
        onChange={change}
        problem={wrong}
      />
      <Problem
        takesFocus
        text={refused && isUnclear ? `${refused} ${t('note.unclear')}` : refused}
      />
      {isUnclear && !refused && <p className="font-semibold">{t('note.unclear')}</p>}
      <div className="justify-self-start">
        <MainButton label={t(busy ? 'note.busy' : 'note.save')} busy={busy} />
      </div>
    </form>
  );
}

interface NoteListProps extends NotesPartProps {
  deleted: readonly string[];
  unsure: string | undefined;
  onBegin: () => void;
  onDeleted: (note: string) => void;
  /** Until the notes are loaded again. */
  onUnsure: (note: string) => void;
  /** That one isn't there any more. */
  onGone: () => void;
}

const part = ({ notes, moreNotes }: Pick<OpenedRequest, 'notes' | 'moreNotes'>) => ({
  rows: notes,
  next: moreNotes ? notes.at(-1)?.id : undefined,
});

const textOf = ({ id }: RequestNote) => `${id}-text`;

function NoteList(props: NoteListProps) {
  const { practice, page, request, isPracticeAdmin, deleted, reload } = props;
  const { unsure, onGone, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const by = ({ author, at }: RequestNote) => ({
    name: isolated(author ?? t('history.actor.PERSON')),
    moment: momentText(at),
  });
  const { id } = request;
  const load = useCallback(
    async (before: string | undefined, signal: AbortSignal) =>
      // The newest ones came with the Request.
      before === undefined
        ? { rows: [] }
        : partOf(await earlierNotes(practice, id, page, before, signal), part),
    [practice, id, page],
  );
  const parts = useParts(load, onSessionChanged, part(request));
  const [seen, setSeen] = useState(request.notes);
  if (seen !== request.notes) {
    // They were loaded again. What is open here stays open.
    setSeen(request.notes);
    parts.renew(part(request));
  }
  const notes = parts.rows?.filter((note) => !deleted.includes(note.id)) ?? [];
  const isGone = !reload && unsure !== undefined && !notes.some(({ id }) => id === unsure);
  useEffect(() => {
    if (isGone) {
      onGone();
    }
  }, [isGone, onGone]);
  return (
    <>
      {notes.length === 0 && !parts.hasMore && !parts.problem && <p>{t('note.none')}</p>}
      {notes.length > 0 && (
        <ol className="grid gap-3">
          {notes.map((note) => (
            <li
              key={note.id}
              id={note.id}
              tabIndex={-1}
              className="grid gap-2 rounded-xl border border-line px-4 py-3 wrap-anywhere"
            >
              {/* Only ever text, whatever somebody typed. Each line has its own direction. */}
              <p id={textOf(note)} className="whitespace-pre-line [unicode-bidi:plaintext]">
                {note.text}
              </p>
              <p className="text-sm text-soft">{t('note.by', by(note))}</p>
              {isPracticeAdmin && <DeleteNote {...props} note={note} by={by(note)} />}
            </li>
          ))}
        </ol>
      )}
      <PartsEnd of={parts} label={t('note.more')} />
    </>
  );
}

/** Asks first, because nobody can bring it back. */
function DeleteNote(
  props: NoteListProps & { note: RequestNote; by: { name: string; moment: string } },
) {
  const { practice, page, request, note, by } = props;
  const { onBegin, onDeleted, onUnsure, onChanged, onSessionChanged } = props;
  const { t } = useTranslation();
  const [asked, setAsked] = useState<'yes' | 'kept'>();
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<
    Exclude<DeleteNoteResult, 'done' | 'session-changed'> | 'failed'
  >();
  const question = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (asked === 'yes') {
      question.current?.focus();
    }
  }, [asked]);

  async function remove() {
    onBegin();
    setBusy(true);
    setRefusal(undefined);
    const answer = await deleteNote(practice, request.id, page.openedBy, note.id).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      onDeleted(note.id);
    } else if (answer === 'session-changed') {
      setRefusal('failed');
      onSessionChanged();
    } else {
      setRefusal(answer);
      if (answer === 'not-found' || answer === 'failed') {
        // The list says whether it is still there.
        onUnsure(note.id);
        onChanged();
      }
    }
  }

  if (asked !== 'yes') {
    return (
      <TextButton
        label={t('note.delete', by)}
        describedBy={textOf(note)}
        startsWithFocus={asked === 'kept'}
        onClick={() => {
          onBegin();
          setAsked('yes');
        }}
      />
    );
  }
  return (
    <div className="grid justify-items-start gap-2">
      <p ref={question} tabIndex={-1} aria-describedby={textOf(note)} className="font-semibold">
        {t('note.ask')}
      </p>
      <p>{t('note.askHelp')}</p>
      <Problem takesFocus text={refusal && t(`note.refused.delete.${refusal}`)} />
      <TextButton
        label={t(busy ? 'note.busy' : 'note.deleteNow')}
        busy={busy}
        onClick={() => void remove()}
      />
      <TextButton
        label={t('note.keep')}
        busy={busy}
        onClick={() => {
          setRefusal(undefined);
          setAsked('kept');
        }}
      />
    </div>
  );
}
