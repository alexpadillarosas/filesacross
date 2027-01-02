import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { endRequest, type StopResult } from '../../api/requestStops';
import type { SigningPack } from '../../api/requests';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useUndoText } from './useUndoText';

/** One that a corrected form takes the place of. It says nothing about the Patient. */
export interface OldRequest {
  id: string;
  reference: string;
  /** Of the Old Practice. */
  name: string;
  /** What the server said about closing it. Without it, only its own page can. */
  closing?: SigningPack['requests'][number]['closing'] | undefined;
}

interface OldRequestsProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** Those that were signed and not sent when the correction began, and still aren't closed. */
  requests: OldRequest[];
  /** It has ended, or its Record has arrived, so there is nothing to offer for it any more. */
  onGone: (id: string) => void;
  onSessionChanged: () => void;
}

type Refusal =
  Exclude<StopResult, { result: 'done' | 'wrong' | 'session-changed' }>['result'] | 'failed';

/** After these, there is nothing to close any more. */
const GONE: readonly Refusal[] = ['request-ended', 'request-received', 'not-found'];

/** Offers to close what a corrected form takes the place of. Nothing is closed by itself. */
export function OldRequests(props: OldRequestsProps) {
  const { practice, email, requests, onGone, onSessionChanged } = props;
  const { t } = useTranslation();
  const undoText = useUndoText();
  const [asked, setAsked] = useState<string>();
  /** Its button is there again, and gets the focus back. */
  const [kept, setKept] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [closed, setClosed] = useState<string>();
  const [refusal, setRefusal] = useState<Refusal>();
  /** Sent meanwhile. What its end does then stands on its own page. */
  const [sent, setSent] = useState<string[]>([]);
  if (requests.length === 0 && !closed && !refusal) {
    return null;
  }

  async function close({ id, reference }: OldRequest, since: string) {
    setBusy(true);
    setRefusal(undefined);
    const ending = { kind: 'close', choice: 'WRONG_DETAILS', note: '' } as const;
    const answer = await endRequest(
      ...([practice, id, email] as const),
      { status: 'READY_TO_SEND', since, telling: 'NOBODY' },
      ending,
    ).catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    switch (answer.result) {
      case 'done':
        setAsked(undefined);
        setClosed(reference);
        onGone(id);
        break;
      case 'session-changed':
        setRefusal('failed');
        onSessionChanged();
        break;
      // The reason is one of the list, so this never comes.
      case 'wrong':
        setRefusal('failed');
        break;
      default:
        setRefusal(answer.result);
        if (GONE.includes(answer.result)) {
          setAsked(undefined);
          onGone(id);
        } else if (answer.result === 'request-changed') {
          setAsked(undefined);
          setSent((before) => [...before, id]);
        }
    }
  }

  return (
    <section className="grid gap-3 rounded-xl border border-line px-4 py-3">
      <h2 className="text-lg font-bold">{t('correct.oldHeading')}</h2>
      <News takesFocus text={closed && t('correct.closed', { reference: closed })} />
      <Problem
        takesFocus
        text={
          refusal &&
          t(refusal === 'request-changed' ? 'correct.changed' : `stop.refused.${refusal}`)
        }
      />
      {requests.length > 0 && <p>{t('correct.oldHelp')}</p>}
      <ul className="grid gap-3">
        {requests.map(({ closing, ...one }) => (
          <li key={one.id} className="grid gap-1 wrap-anywhere">
            <Link
              to={`/requests/${one.id}`}
              target="_blank"
              rel="noopener"
              className="justify-self-start rounded text-act underline"
            >
              {t('correct.old', { ...one })}
            </Link>
            {!closing || sent.includes(one.id) ? (
              <p>{t('correct.sent')}</p>
            ) : asked === one.id ? (
              <Question
                text={t('correct.question', {
                  ...one,
                  undo: undoText(closing.reopening, false),
                })}
                busy={busy}
                onClose={() => void close(one, closing.since)}
                onKeep={() => {
                  setAsked(undefined);
                  setKept(one.id);
                  setRefusal(undefined);
                }}
              />
            ) : (
              <TextButton
                label={t('correct.close', { ...one })}
                busy={busy}
                startsWithFocus={kept === one.id}
                onClick={() => {
                  setAsked(one.id);
                  setKept(undefined);
                  setClosed(undefined);
                  setRefusal(undefined);
                }}
              />
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}

interface QuestionProps {
  text: string;
  busy: boolean;
  onClose: () => void;
  onKeep: () => void;
}

/** It says first whether it can be undone. */
function Question({ text, busy, onClose, onKeep }: QuestionProps) {
  const { t } = useTranslation();
  const place = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    place.current?.focus();
  }, []);
  return (
    <div className="grid gap-3">
      <p ref={place} tabIndex={-1} className="font-semibold">
        {text}
      </p>
      <div className="justify-self-start">
        <MainButton
          label={t(busy ? 'stop.busy' : 'correct.closeNow')}
          busy={busy}
          onClick={onClose}
        />
      </div>
      <TextButton label={t('correct.keep')} busy={busy} onClick={onKeep} />
    </div>
  );
}
