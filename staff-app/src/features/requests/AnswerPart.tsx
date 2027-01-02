import { useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenedRequest } from '../../api/requests';
import { resumeRequest, type ResumeResult } from '../../api/sendings';
import { Detail } from '../../shared/Detail';
import { LINK } from '../../shared/link';
import { News } from '../../shared/News';
import { NoNewRequests, useNewRequestsStopped } from '../../shared/NoNewRequests';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { ifTooLate, useWhenItCloses } from './round';
import type { Reload } from './WhoSigned';
import { WithoutNames } from './withoutNames';

interface AnswerPartProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Answer = OpenedRequest['answers'][number];
type Refusal = Exclude<ResumeResult, 'done' | 'session-changed'> | 'failed';

/** After these, the same button can be pressed again. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** What the Old Practice answered instead of sending the Record, and what Staff can do about it. */
export function AnswerPart(props: AnswerPartProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<Refusal>();
  /** The answer after which this person let the Old Practice go on. A later one is another one. */
  const [resumed, setResumed] = useState<{ id: string; isOnHold: boolean }>();
  const { answers, status, oldPractice } = request;
  const [newest] = answers;
  const isRefused = status === 'REFUSED';
  const counts = isRefused || status === 'CANNOT_UPLOAD';
  const current = counts && newest?.id !== resumed?.id ? newest : undefined;
  const earlier = current ? answers.slice(1) : answers;
  const isDone = resumed !== undefined && !current;
  const done = request.sent?.lockedAt
    ? 'answer.doneLocked'
    : resumed?.isOnHold
      ? 'answer.doneOnHold'
      : 'answer.done';

  useWhenItCloses(request, () => {
    setResumed(undefined);
    setRefusal(ifTooLate);
  });

  async function resume(shown: string) {
    setBusy(true);
    setRefusal(undefined);
    const answer = await resumeRequest(practice, request.id, email, shown).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      setResumed({ id: shown, isOnHold: request.resume?.link === 'ON_HOLD' });
      onChanged();
    } else if (answer === 'session-changed') {
      setRefusal('failed');
      onSessionChanged();
    } else {
      setRefusal(answer);
      if (!CAN_REPEAT.includes(answer)) {
        onChanged();
      }
    }
  }

  if (answers.length === 0 && !refusal) {
    return null;
  }
  return (
    <section className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('answer.title')}</h2>
      <News takesFocus text={isDone ? t(done) : undefined} />
      {current && (
        <>
          <Given answer={current} name={oldPractice.name} />
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">
            {t('answer.phone', { phone: groupPhone(oldPractice.phone) })}
          </p>
          <p className="text-soft">{t('answer.usb')}</p>
        </>
      )}
      <Problem takesFocus text={refusal && t(`answer.refused.${refusal}`)} />
      {(isDone || refusal) && reload === 'failed' && (
        <>
          <Problem text={t('answer.notLoaded')} />
          <TextButton label={t('answer.again')} onClick={onChanged} />
        </>
      )}
      {current && !isRefused && (
        <Resume
          request={request}
          busy={busy}
          onResume={() => {
            void resume(current.id);
          }}
        />
      )}
      {current && isRefused && (
        <>
          <p>{t(isStopped ? 'answer.refusedHelpStopped' : 'answer.refusedHelp')}</p>
          <NoNewRequests />
          {!isStopped && (
            <>
              <Link to={`/prepare/${request.pack}/another`} className={LINK}>
                {t('answer.another')}
              </Link>
              <p className="text-soft">{t('answer.anotherHelp')}</p>
            </>
          )}
        </>
      )}
      {earlier.length > 0 && (
        <details className="w-full">
          <summary className="cursor-pointer rounded font-semibold">
            {t('answer.earlier', { count: earlier.length })}
          </summary>
          <ul className="grid gap-3 pt-3">
            {earlier.map((one) => (
              <li key={one.id} className="rounded-xl border border-line px-4 py-3">
                <Given answer={one} name={oldPractice.name} />
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  );
}

interface ResumeProps {
  request: OpenedRequest;
  busy: boolean;
  onResume: () => void;
}

/** With any other, nobody can answer with this link again. */
const STILL_THERE = { WORKS: true, LOCKED: true, ON_HOLD: true };

/** With the end of the link, because with a link that is over, resuming helps nobody. */
function Resume({ request, busy, onResume }: ResumeProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const isStopped = useNewRequestsStopped();
  const { resume, pack } = request;
  const news = request.sent?.addressNews;
  const isAddressOver = Boolean(news) && news !== 'PROPOSED';
  if (!resume) {
    return null;
  }
  return resume.link in STILL_THERE && resume.until ? (
    <>
      <p>
        {resume.link === 'LOCKED'
          ? t('answer.resumeLocked')
          : resume.link === 'ON_HOLD'
            ? t('answer.resumeOnHold')
            : t('answer.resumeHelp', { moment: momentText(resume.until) })}
      </p>
      <TextButton
        label={t(busy ? 'answer.busy' : 'answer.resume')}
        busy={busy}
        onClick={onResume}
      />
    </>
  ) : (
    <>
      <p>{t('answer.over')}</p>
      {/* This one can be sent again then, and the part about that says how. */}
      {!isAddressOver && <NoNewRequests />}
      {!isAddressOver && !isStopped && (
        <>
          <p>{t('answer.overNew')}</p>
          <Link to={`/prepare/${pack}/another`} className={LINK}>
            {t('answer.new')}
          </Link>
        </>
      )}
    </>
  );
}

/** What it wrote is shown as its own words and is never a link, because anything can stand there. */
function Given({ answer, name }: { answer: Answer; name: string }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const { id, kind, reason, at } = answer;
  // Somebody can have written about the Patient.
  const showFirst = useContext(WithoutNames);
  const place = `reason-${id}`;
  return (
    <dl className="grid gap-2">
      <Detail label={t('answer.is')}>
        {kind && i18n.exists(`answer.kind.${kind}`)
          ? t(`answer.kind.${kind}`)
          : t('answer.unknown')}
      </Detail>
      <Detail label={t('answer.at')}>{momentText(at)}</Detail>
      <Detail label={t('answer.reason', { name })}>
        {!reason ? (
          t('answer.noReason')
        ) : showFirst ? (
          <TextButton
            label={t('map.panel.details')}
            onClick={() => {
              showFirst(place);
            }}
          />
        ) : (
          <span id={place} tabIndex={-1} dir="auto">
            {reason}
          </span>
        )}
      </Detail>
    </dl>
  );
}
