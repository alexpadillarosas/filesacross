import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  confirmRightPatient,
  type RightPatientResult,
  type ShownFiles,
} from '../../api/rightPatient';
import type { OpenedRequest } from '../../api/requests';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { AdditionsWarning, EndsAdding, useAdditions } from './Adding';
import { PersonTold } from './PersonTold';
import type { Reload } from './WhoSigned';

interface RightPatientPartProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** With at least one file. */
  request: OpenedRequest;
  /** Whether this page knows that its last download failed or hasn't begun. */
  isMissing: (file: string) => boolean;
  reload: Reload;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  /** Every file is being deleted. Nothing of them may stay on the page. */
  onConfirmed: () => void;
  onSessionChanged: () => void;
}

/** What the question is about. Whoever answers has read about these files and no others. */
interface Asked extends ShownFiles {
  /** That can be downloaded. */
  count: number;
}

interface Said {
  why: Exclude<RightPatientResult, 'done' | 'session-changed'> | 'no-answer';
  files: readonly string[];
  /** Once the page shows what it is about. Later changes of the page say nothing new about it. */
  then?: { hasNew: boolean };
}

/** After these, the same question can be answered again as it is. */
const CAN_REPEAT = 'temporarily-unavailable';
/** With a warning, because it deletes what is being checked. */
const MUST_KNOW = 'additions-running';

/**
 * Whether all files are the Patient's (FR-26). After "yes" every copy is deleted for good, so it asks
 * again first, and nothing is chosen in advance. There is no button until every file was downloaded.
 */
export function RightPatientPart(props: RightPatientPartProps) {
  const { practice, email, request, isMissing, reload, onChanged, onConfirmed, onSessionChanged } =
    props;
  const { t } = useTranslation();
  const [asked, setAsked] = useState<Asked>();
  const [isSending, setSending] = useState(false);
  const [said, setSaid] = useState<Said>();
  const place = useRef<HTMLDivElement>(null);
  /** The question is closed, and its button is there again. */
  const [isBack, setBack] = useState(false);
  useLayoutEffect(() => {
    if (isBack) {
      place.current?.querySelector('button')?.focus();
    }
  }, [isBack]);

  const all = request.rounds.flatMap(({ files }) => files);
  const ids = all.map(({ id }) => id);
  const files = all.filter(({ blocked }) => !blocked);
  const blocked = all.filter((file) => file.blocked).map(({ id }) => id);
  const missing = files.filter(({ id, firstDownloadedAt }) => !firstDownloadedAt || isMissing(id));
  const [newest] = request.rounds;
  // It says nothing until the page shows what it is about, and the question waits for that.
  const isOpen =
    said !== undefined && said.why !== CAN_REPEAT && said.why !== MUST_KNOW && !said.then;
  const isLooking = isOpen && reload === 'loading';
  const isBusy = isSending || isLooking;
  if (isOpen && !isLooking) {
    if (asked) {
      setAsked(undefined);
    }
    if (reload !== 'failed') {
      setSaid({ ...said, then: { hasNew: ids.some((id) => !said.files.includes(id)) } });
    }
  }

  if (asked && !isBusy && missing.length > 0) {
    // Somebody downloads one again, or the browser says only now that it couldn't save one.
    setAsked(undefined);
  }

  /** The server knows it before this page, and then the page is being loaded again. */
  const additions = useAdditions(
    request.adding,
    said?.why === MUST_KNOW && reload !== undefined,
    !isSending && reload === undefined,
  );

  /** What was being checked has arrived since. */
  const hasArrived = said?.why === MUST_KNOW && ids.some((id) => !said.files.includes(id));
  if (asked && !isSending && hasArrived) {
    setAsked(undefined);
  }

  async function confirm({ newest, files, blocked }: Asked, endsAdditions: string | undefined) {
    setSending(true);
    setSaid(undefined);
    const shown = { newest, files, blocked, ...(endsAdditions !== undefined && { endsAdditions }) };
    const answer = await confirmRightPatient(practice, request.id, email, shown).catch(
      () => 'no-answer' as const,
    );
    setSending(false);
    switch (answer) {
      case 'done':
        setAsked(undefined);
        onConfirmed();
        break;
      case 'session-changed':
        setSaid({ why: CAN_REPEAT, files });
        onSessionChanged();
        break;
      default:
        setSaid({ why: answer, files });
        if (answer !== CAN_REPEAT) {
          onChanged();
        }
    }
  }

  if (!newest || files.length === 0) {
    return null;
  }
  const patient = isolated(request.patient);
  const count = files.length;
  const names = { count, patient };
  // A question about "all" would be about the blocked ones too, which nobody can open.
  const isRest = blocked.length > 0;
  const isOver = said?.why === 'files-not-downloaded' && missing.length === 0;
  const problem =
    !said || isBusy || isOver
      ? undefined
      : isOpen
        ? t(said.why === 'no-answer' ? 'right.unknown' : 'right.notLoaded')
        : said.why === 'files-changed'
          ? t(said.then?.hasNew ? 'right.newFiles' : 'right.otherFiles')
          : said.why === MUST_KNOW
            ? // The warning says it, as long as there is one.
              additions.isWarned
              ? undefined
              : t(hasArrived ? 'right.newFiles' : 'right.additionsGone')
            : t(`right.refused.${said.why}`);
  if (asked) {
    return (
      <Question
        {...{ asked, patient, problem, request }}
        isWarned={additions.isWarned}
        knowsAdditions={additions.sentAt !== undefined}
        arrival={request.arrival}
        busy={isBusy}
        onYes={() => {
          additions.accept(additions.sentAt);
          void confirm(asked, additions.sentAt);
        }}
        onNo={() => {
          setAsked(undefined);
          setSaid(undefined);
          setBack(true);
        }}
      />
    );
  }
  return (
    <div ref={place} className="grid w-full grid-cols-1 gap-3">
      <h2 className="text-lg font-bold">
        {t(isRest ? 'right.titleOfRest' : 'right.title', names)}
      </h2>
      <Problem takesFocus text={problem} />
      {problem && isOpen && <TextButton label={t('right.again')} onClick={onChanged} />}
      <p>{t('right.help', { count })}</p>
      {missing.length > 0 && (
        <div className="rounded-xl bg-needbg px-4 py-3 text-need">
          <p>{t(isRest ? 'right.missingOfRest' : 'right.missing')}</p>
          <ul className="list-disc pl-5">
            {missing.map(({ id, name }) => (
              <li key={id}>
                <bdi>{name}</bdi>
              </li>
            ))}
          </ul>
        </div>
      )}
      <p aria-live="polite" className="sr-only">
        {missing.length === 0 && t(isRest ? 'right.readyOfRest' : 'right.ready')}
      </p>
      {missing.length === 0 && (
        <MainButton
          label={t(isRest ? 'right.yesOfRest' : 'right.yes', names)}
          onClick={() => {
            setAsked({ newest: newest.id, files: ids, blocked, count });
            setSaid(undefined);
            setBack(false);
          }}
        />
      )}
    </div>
  );
}

interface QuestionProps {
  asked: Asked;
  arrival: OpenedRequest['arrival'];
  patient: string;
  problem: string | undefined;
  request: OpenedRequest;
  /** Missing files are being checked, and would be deleted, too. */
  isWarned: boolean;
  /** Whether the page knows which ones. */
  knowsAdditions: boolean;
  busy: boolean;
  onYes: () => void;
  onNo: () => void;
}

/** What somebody says with it, and that it can't be undone. */
function Question(props: QuestionProps) {
  const { asked, patient, problem, request, arrival, isWarned, knowsAdditions, busy } = props;
  const { onYes, onNo } = props;
  const { t } = useTranslation();
  const { count } = asked;
  const blocked = asked.blocked.length;
  const names = { count, patient };
  const id = useId();
  const title = useRef<HTMLHeadingElement>(null);
  const here = useRef<HTMLDivElement>(null);
  const startsWithTitle = useRef(!isWarned);
  // Before the title gets the focus, because somebody can press Escape at once.
  useLayoutEffect(() => {
    const part = here.current;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !event.repeat && !event.defaultPrevented) {
        // It is for this, and not for the panel around it.
        event.preventDefault();
        if (!busy) {
          onNo();
        }
      }
    };
    part?.addEventListener('keydown', onKey);
    return () => {
      part?.removeEventListener('keydown', onKey);
    };
  }, [busy, onNo]);
  useLayoutEffect(() => {
    if (startsWithTitle.current) {
      title.current?.focus();
    }
  }, []);
  return (
    <div
      ref={here}
      role="group"
      aria-labelledby={id}
      className="grid w-full grid-cols-1 gap-3 rounded-xl border border-line px-4 py-3"
    >
      <h2 ref={title} id={id} tabIndex={-1} className="text-lg font-bold">
        {t(blocked > 0 ? 'right.questionTitleOfRest' : 'right.questionTitle', names)}
      </h2>
      <p>{t(blocked > 0 ? 'right.saysOfRest' : 'right.says', names)}</p>
      <p>{t('right.downloadAgain', { count })}</p>
      <p className="font-semibold">{t('right.deletes', { count })}</p>
      {blocked > 0 && <p>{t('right.deletesBlocked', { count: blocked })}</p>}
      {request.blocking?.waiting && <p>{t('right.noRightFile')}</p>}
      <p>{t('right.stays')}</p>
      <EndsAdding request={request} />
      <PersonTold told={arrival} about="ARRIVED" />
      <Problem takesFocus text={problem} />
      {isWarned ? (
        <AdditionsWarning busy={busy} isLooking={!knowsAdditions} onWait={onNo} onGoOn={onYes} />
      ) : (
        <>
          <MainButton label={t(busy ? 'right.busy' : 'right.now')} busy={busy} onClick={onYes} />
          <TextButton label={t('right.back')} busy={busy} onClick={onNo} />
        </>
      )}
    </div>
  );
}
