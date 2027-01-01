import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import type { UploadedFiles } from '../../../api/uploads';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Lines } from '../../../shared/Lines';
import { Notice } from '../../../shared/Notice';
import { momentOf } from '../time';
import { helpFor, LeaveOut, reasonOf } from './Refused';
import { sizeOf } from './size';
import type { UploadStore, UploadView } from './uploads';

const when = (at: string) =>
  new Intl.DateTimeFormat('en-AU', { dateStyle: 'full', timeStyle: 'short' }).format(
    Date.parse(at),
  );

interface SentProps {
  sent: NonNullable<UploadedFiles['sent']>;
  answerBy: UploadedFiles['answerBy'];
  endings: UploadedFiles['limits']['endings'];
  view: UploadView;
  store: UploadStore;
  practice: SentRequest['practice'];
}

/** What was sent. It doesn't say that the other practice has it, because the checks still go on. */
export function Sent({ sent, answerBy, endings, view, store, practice }: SentProps) {
  const { t } = useTranslation();
  const { files, notSent } = view;
  const leftOut = view.refused.filter((file) => file.leftOut);
  const others = view.refused.filter((file) => !file.leftOut);
  const isAsked = others.length > 0;
  /** Those that somebody saw when the question was opened, and no later ones. */
  const [leaving, setLeaving] = useState<typeof others>();
  if (
    leaving &&
    !(files.length > 0 && leaving.some(({ id }) => others.some((one) => one.id === id)))
  ) {
    // Somebody else answered. A later question is about other files, so it opens nothing by itself.
    setLeaving(undefined);
  }
  const isLate = files.some((file) => file.isLate);
  const incomplete = useRef<HTMLDivElement>(null);
  const before = useRef(view.leftOut);
  const wasAsked = useRef(isAsked);
  useEffect(() => {
    // The buttons went away under the keyboard.
    if (wasAsked.current && !isAsked && document.activeElement === document.body) {
      incomplete.current?.focus();
    }
    wasAsked.current = isAsked;
  }, [isAsked]);
  useEffect(() => {
    if (view.leftOut !== before.current) {
      before.current = view.leftOut;
      incomplete.current?.focus();
    }
  }, [view.leftOut]);
  return (
    <>
      <Notice
        text={
          !isAsked
            ? undefined
            : files.length === 0
              ? t('upload.returned.ALL_REFUSED')
              : t('upload.asked.text', { count: others.length })
        }
      />
      {isAsked && (
        <div className="grid gap-3">
          {files.length > 0 && answerBy && (
            <p>{t('upload.asked.until', { time: momentOf(answerBy) })}</p>
          )}
          {files.length > 0 && (
            <MainButton
              label={t('upload.asked.sendOthers')}
              busy={view.answering}
              onClick={() => {
                setLeaving(others);
              }}
            />
          )}
          <TextButton
            label={t('upload.asked.replace')}
            busy={view.answering}
            onClick={store.takeBack}
          />
        </div>
      )}
      <Notice
        takesFocus={view.answerProblem === 'answered'}
        text={view.answerProblem && t(`upload.asked.${view.answerProblem}`)}
      />
      {leaving && (
        <LeaveOut
          files={leaving}
          isSent
          practice={practice}
          onReplace={() => {
            setLeaving(undefined);
            store.takeBack();
          }}
          onLeaveOut={() => {
            setLeaving(undefined);
            store.sendOthers(leaving.map(({ id }) => id));
          }}
          onClose={() => {
            setLeaving(undefined);
          }}
        />
      )}
      <Notice
        takesFocus={view.justSent && view.answerProblem === undefined}
        text={isAsked ? undefined : t('upload.sent')}
      />
      <p aria-live="polite" className={isLate ? undefined : 'sr-only'}>
        {isLate && t(isAsked ? 'upload.asked.late' : 'upload.sentLate')}
      </p>
      <Lines
        lines={[
          { label: t('upload.sentAt'), value: when(sent.at) },
          { label: t('upload.sentBy'), value: sent.name },
          { label: t('upload.kindSent'), value: t(`upload.${sent.kind}`) },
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
              file: file.name,
              reason: reasonOf(t, file),
              practice: practice.name,
            })}
          </p>
        ))}
      </div>
      {files.length + others.length > 0 && (
        <ul aria-label={t('upload.files')} className="grid gap-3">
          {files.map(({ key, name, size, state }) => (
            <li key={key}>
              <p>
                <bdi className="font-semibold">{name}</bdi> ({sizeOf(size)})
              </p>
              <p>{t(state === 'passed' ? 'upload.state.passed' : 'upload.state.checking')}</p>
            </li>
          ))}
          {others.map((file) => (
            <li key={file.key} className="grid gap-2">
              <p>
                <bdi className="font-semibold">{file.name}</bdi> ({sizeOf(file.size)})
              </p>
              <p className="rounded-xl bg-needbg px-3 py-2 text-need">{reasonOf(t, file)}</p>
              <p>{helpFor(t, file, endings)}</p>
            </li>
          ))}
        </ul>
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
