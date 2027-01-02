import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { UploadedFiles } from '../../../api/uploads';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Lines } from '../../../shared/Lines';
import { Notice } from '../../../shared/Notice';
import { TextField } from '../../../shared/TextField';
import { momentOf } from '../time';
import { helpFor, LeaveOut, reasonOf } from './Refused';
import { nameOf, resultOf, type People } from './result';
import { sizeOf } from './size';
import type { NotAdded, UploadStore, UploadView } from './uploads';
import { CancelSending, ConfirmProblems, RemoveSent, Whose } from './Whose';

const when = (at: string) =>
  new Intl.DateTimeFormat('en-AU', { dateStyle: 'full', timeStyle: 'short' }).format(
    Date.parse(at),
  );

const isOfRemoval = (
  one: NotAdded,
): one is NotAdded & { why: 'NOT_REMOVED' | 'KEPT' | 'KEPT_LAST' } =>
  one.why === 'NOT_REMOVED' || one.why === 'KEPT' || one.why === 'KEPT_LAST';

interface SentProps {
  sent: NonNullable<UploadedFiles['sent']>;
  answerBy: UploadedFiles['answerBy'];
  limits: UploadedFiles['limits'];
  /** Whether nothing can take the place of a refused file any more. */
  isTimeOver: boolean;
  view: UploadView;
  store: UploadStore;
  people: People;
  /** As in the form that sent them. */
  isForMore: boolean;
  /** A file that was missing. Nobody was asked what it is, and after the time only answers count. */
  isAdding: boolean;
}

/** What was sent. It doesn't say that the other practice has it, because the checks still go on. */
export function Sent(props: SentProps) {
  const { sent, answerBy, limits, isTimeOver, view, store, people } = props;
  const { t } = useTranslation();
  const { isForMore, isAdding } = props;
  const canChange = !isAdding || !isTimeOver;
  const { practice } = people;
  const { files, notSent } = view;
  const leftOut = view.refused.filter((file) => file.leftOut);
  const others = view.refused.filter((file) => !file.leftOut);
  const isAsked = others.length > 0;
  /** What was somebody else's is no fault of the files, and nobody misses it. */
  const notTheirs = others.filter(({ why }) => why === 'NOT_THEIRS');
  const notAccepted = others.filter(({ why }) => why !== 'NOT_THEIRS');
  const questions = files.filter(({ state }) => state === 'question');
  const isWaiting = isAsked || questions.length > 0;
  /** When that was sent which somebody saw when the question was opened. */
  const [cancelling, setCancelling] = useState<string>();
  if (cancelling !== undefined && isAsked) {
    setCancelling(undefined);
  }
  const [removing, setRemoving] = useState<string>();
  const inQuestion = files.find(({ key }) => key === removing);
  if (removing !== undefined && !(inQuestion && files.length > 1)) {
    // Somebody else was faster.
    setRemoving(undefined);
  }
  /** Those that somebody saw when the question was opened, and no later ones. */
  const [leaving, setLeaving] = useState<typeof others>();
  if (
    leaving &&
    !(files.length > 0 && leaving.some(({ id }) => others.some((one) => one.id === id)))
  ) {
    // Somebody else answered. A later question is about other files, so it opens nothing by itself.
    setLeaving(undefined);
  }
  const notRemoved = view.notAdded.find(isOfRemoval);
  const isLate = files.some((file) => file.isLate);
  const incomplete = useRef<HTMLDivElement>(null);
  const state = useRef<HTMLDivElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const hasLeftOut = leftOut.length > 0;
  const whoAnswers = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const is = view.confirmProblem?.is;
    if (is === 'name-missing' || is === 'name-too-long') {
      // It stands above the files, perhaps out of sight.
      whoAnswers.current?.querySelector('input')?.focus();
    }
  }, [view.confirmProblem]);
  const isRemoving = view.removing !== undefined;
  const wasRemoving = useRef(isRemoving);
  useEffect(() => {
    if (wasRemoving.current && !isRemoving && document.activeElement === document.body) {
      list.current?.focus();
    }
    wasRemoving.current = isRemoving;
  }, [isRemoving]);
  const before = useRef(view.leftOut);
  const wasAsked = useRef(isAsked);
  useEffect(() => {
    // The buttons went away under the keyboard.
    if (wasAsked.current && !isAsked && document.activeElement === document.body) {
      (hasLeftOut ? incomplete : state).current?.focus();
    }
    wasAsked.current = isAsked;
  }, [isAsked, hasLeftOut]);
  useEffect(() => {
    if (view.leftOut !== before.current) {
      before.current = view.leftOut;
      (hasLeftOut ? incomplete : state).current?.focus();
    }
  }, [view.leftOut, hasLeftOut]);
  return (
    <>
      <Notice
        text={
          notAccepted.length === 0
            ? undefined
            : files.length === 0
              ? t(isTimeOver ? 'upload.asked.noneOver' : 'upload.returned.ALL_REFUSED', practice)
              : t(isTimeOver ? 'upload.asked.textOver' : 'upload.asked.text', {
                  count: notAccepted.length,
                })
        }
      />
      <Notice
        text={
          notTheirs.length === 0
            ? undefined
            : t('upload.notTheirs.sent', {
                ...practice,
                count: notTheirs.length,
                files: new Intl.ListFormat('en-AU').format(
                  notTheirs.map((file) => nameOf(t, file)),
                ),
              })
        }
      />
      {isAsked && (
        <div className="grid gap-3">
          {files.length > 0 && (
            <MainButton
              label={t('upload.asked.sendOthers')}
              busy={view.answering}
              onClick={() => {
                if (notAccepted.length === 0) {
                  // The record isn't incomplete without what is about somebody else.
                  store.sendOthers(others.map(({ id }) => id));
                } else {
                  setLeaving(others);
                }
              }}
            />
          )}
          {!isTimeOver && (
            <TextButton
              label={t('upload.asked.replace')}
              busy={view.answering}
              onClick={store.takeBack}
            />
          )}
        </div>
      )}
      <Notice
        takesFocus={view.answerProblem === 'answered'}
        text={view.answerProblem && t(`upload.asked.${view.answerProblem}`)}
      />
      {questions.length > 0 && (
        <>
          <Notice text={t('upload.whose.sent', { ...practice, count: questions.length })} />
          <div ref={whoAnswers}>
            <TextField
              label={t('upload.name')}
              value={view.name}
              onChange={store.setName}
              readOnly={view.confirming !== undefined}
              problem={
                view.confirmProblem?.is === 'name-missing' ||
                view.confirmProblem?.is === 'name-too-long'
                  ? t(`upload.problem.${view.confirmProblem.is}`)
                  : undefined
              }
            />
          </div>
        </>
      )}
      {isWaiting && files.length > 0 && answerBy && (
        <p>
          {t(isTimeOver ? 'upload.asked.untilOver' : 'upload.asked.until', {
            time: momentOf(answerBy),
          })}
        </p>
      )}
      <ConfirmProblems view={view} />
      {leaving && (
        <LeaveOut
          files={leaving.filter(({ why }) => why !== 'NOT_THEIRS')}
          isSent
          practice={practice}
          onReplace={
            isTimeOver
              ? undefined
              : () => {
                  setLeaving(undefined);
                  store.takeBack();
                }
          }
          onLeaveOut={() => {
            setLeaving(undefined);
            store.sendOthers(leaving.map(({ id }) => id));
          }}
          onClose={() => {
            setLeaving(undefined);
          }}
        />
      )}
      <div ref={state} tabIndex={-1}>
        <Notice
          takesFocus={view.justSent && view.answerProblem === undefined}
          text={isWaiting ? undefined : t('upload.sent')}
        />
      </div>
      <p aria-live="polite" className={isLate ? undefined : 'sr-only'}>
        {isLate && t(isWaiting ? 'upload.asked.late' : 'upload.sentLate')}
      </p>
      <Lines
        lines={[
          { label: t('upload.sentAt'), value: when(sent.at) },
          { label: t('upload.sentBy'), value: sent.name },
          ...(isAdding
            ? []
            : [
                {
                  label: t('upload.kindSent'),
                  value: t(`${isForMore ? 'upload.forMore' : 'upload'}.${sent.kind}`),
                },
              ]),
        ]}
      />
      <div
        ref={incomplete}
        tabIndex={-1}
        className={
          leftOut.length > 0 ? 'grid gap-2 rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'
        }
      >
        {leftOut.length > 0 && <p className="font-semibold">{t('upload.incomplete.about')}</p>}
        {leftOut.map((file) => (
          <p key={file.key}>
            {t('upload.sentWithout', {
              file: nameOf(t, file),
              reason: reasonOf(t, file),
              practice: practice.name,
            })}
          </p>
        ))}
      </div>
      {files.length + others.length > 0 && (
        <ul ref={list} tabIndex={-1} aria-label={t('upload.files')} className="grid gap-3">
          {files.map((file) => {
            const { key, name, size, state, compared } = file;
            return (
              <li key={key} data-file={key} className="grid gap-2">
                <p>
                  <bdi className="font-semibold">{name}</bdi> ({sizeOf(size)})
                </p>
                <p>{t(state === 'checking' ? 'upload.state.checking' : 'upload.state.passed')}</p>
                {state === 'passed' && compared && <p>{resultOf(t, name, compared, people)}</p>}
                <Whose file={file} view={view} store={store} people={people} />
                {/* Without the last one, nothing would be sent. That is "Cancel sending". */}
                {files.length > 1 && canChange && (
                  <TextButton
                    label={t('upload.remove', { file: name })}
                    busy={isRemoving || view.answering || view.confirming !== undefined}
                    onClick={() => {
                      setRemoving(key);
                    }}
                  />
                )}
              </li>
            );
          })}
          {others.map((file) => (
            <li key={file.key} data-file={file.key} className="grid gap-2">
              <p>
                <bdi className="font-semibold">{nameOf(t, file)}</bdi> ({sizeOf(file.size)})
              </p>
              <p data-whose tabIndex={-1} className="rounded-xl bg-needbg px-3 py-2 text-need">
                {reasonOf(t, file)}
              </p>
              {!isTimeOver && file.why !== 'NOT_THEIRS' && (
                <p>{helpFor(t, file, limits.endings, people)}</p>
              )}
            </li>
          ))}
        </ul>
      )}
      {inQuestion && (
        <RemoveSent
          name={inQuestion.name}
          practice={practice}
          onRemove={() => {
            setRemoving(undefined);
            store.remove(inQuestion.key);
          }}
          onClose={() => {
            setRemoving(undefined);
          }}
        />
      )}
      <Notice text={notRemoved && t(`upload.not.${notRemoved.why}`, { file: notRemoved.name })} />
      {/* While a file is missing, "Replace files" does the same. */}
      {!isAsked && canChange && (
        <TextButton
          label={t('upload.cancel.open')}
          busy={view.answering}
          onClick={() => {
            setCancelling(sent.at);
          }}
        />
      )}
      {cancelling !== undefined && (
        <CancelSending
          practice={practice}
          hours={limits.unsentHours}
          isTimeOver={isTimeOver}
          onCancel={() => {
            setCancelling(undefined);
            store.cancel(cancelling);
          }}
          onClose={() => {
            setCancelling(undefined);
          }}
        />
      )}
      {notSent.length > 0 && (
        <Notice
          text={t('upload.notSent', {
            ...practice,
            files: new Intl.ListFormat('en-AU').format(notSent),
          })}
        />
      )}
      <p>{t('upload.question', practice)}</p>
    </>
  );
}
