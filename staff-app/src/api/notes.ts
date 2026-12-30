import { api } from './client';
import type { components } from './generated/staff';
import { refusalOf, type OpenedBy, type OpenResult } from './requests';

type Schemas = components['schemas'];

/** So many characters a note can have. The server and the database have the same limit. */
export const LONGEST_NOTE = 2000;

/** What somebody of the practice wrote about a Request. */
export type RequestNote = Schemas['RequestNote'];
/** What is wrong with a new one. */
export type WrongNote = Schemas['NoteProblem']['why'];

export type AddNoteResult =
  | { result: 'done' }
  /** At most so many characters. */
  | { result: 'wrong'; why: WrongNote; most: number }
  | { result: 'limit'; nextAt: string }
  /** It was saved before, and somebody deleted it since then. */
  | { result: 'note-deleted' }
  | { result: 'temporarily-unavailable' | 'not-found' | 'practice-suspended' }
  | { result: 'session-changed' };

/** Rejects when the server didn't decide. It may be saved all the same. */
export async function addNote(
  practice: string,
  request: string,
  /** Of whoever pressed. */
  pressedBy: string,
  text: string,
  /** The same each time that this note is sent, so that a lost answer saves nothing twice. */
  press: string,
): Promise<AddNoteResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/notes',
    { params: { path: { practice, request } }, body: { pressedBy, text, press }, signal },
  );
  if (response.status === 204) {
    return { result: 'done' };
  }
  if (error && 'why' in error) {
    return { result: 'wrong', why: error.why, most: error.most };
  }
  if (error?.code === 'note-deleted' || error?.code === 'temporarily-unavailable') {
    return { result: error.code };
  }
  return refusalOf(error, practice, pressedBy, signal);
}

export type DeleteNoteResult = Exclude<AddNoteResult['result'], 'wrong' | 'limit' | 'note-deleted'>;

/** Only for Practice Admins. Rejects when the server didn't decide. It may be deleted all the same. */
export async function deleteNote(
  practice: string,
  request: string,
  pressedBy: string,
  note: string,
): Promise<DeleteNoteResult> {
  const signal = AbortSignal.timeout(20_000);
  const { response, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/notes/{note}/delete',
    { params: { path: { practice, request, note } }, body: { pressedBy }, signal },
  );
  if (response.status === 204) {
    return 'done';
  }
  if (error?.code === 'temporarily-unavailable') {
    return error.code;
  }
  const { result } = await refusalOf(error, practice, pressedBy, signal);
  if (result === 'limit') {
    throw new Error('No useful answer');
  }
  return result;
}

/** For the page that is open. Rejects when the server didn't answer. */
export async function earlierNotes(
  practice: string,
  request: string,
  opened: OpenedBy,
  /** The note after which to go on. */
  before: string,
  signal: AbortSignal,
): Promise<OpenResult<Schemas['EarlierNotes']>> {
  const { data, error } = await api.POST(
    '/api/staff/practices/{practice}/requests/{request}/notes/earlier',
    { params: { path: { practice, request } }, body: { ...opened, before }, signal },
  );
  return data?.notes
    ? { result: 'done', shown: data }
    : refusalOf(error, practice, opened.openedBy, signal);
}
