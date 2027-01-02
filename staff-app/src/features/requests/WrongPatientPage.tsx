import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  blockFiles,
  type BlockResult,
  type FileAnswer,
  type ShownForBlocking,
} from '../../api/wrongPatient';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { RECORD } from '../../shared/places';
import { Radio } from '../../shared/Radio';
import { TextButton } from '../../shared/TextButton';
import { AdditionsWarning, EndsAdding, useAdditions } from './Adding';
import { useReasonText } from './Missing';
import { OneFile } from './OneFile';
import type { Downloads } from './useDownloads';
import type { Reload } from './WhoSigned';
import type { Blocked } from './WrongPatientResult';

interface WrongPatientPageProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  downloads: Downloads;
  dayText: (moment: string) => string;
  reload: Reload;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  onBlocked: (blocked: Blocked) => void;
  onBack: () => void;
  onSessionChanged: () => void;
}

/** In the order in which they are offered. None of them is chosen in advance. */
const ANSWERS: readonly FileAnswer[] = ['THEIRS', 'SOMEONE_ELSE', 'CANT_TELL'];

type Said =
  | { why: Exclude<BlockResult['result'], 'done' | 'session-changed'> | 'no-answer' }
  /** This page knows it itself. */
  | { why: 'unanswered'; files: readonly string[] };

/** After these, the page is as it was. */
const NOTHING_NEW: readonly Said['why'][] = [
  'temporarily-unavailable',
  'answers-missing',
  'nothing-to-block',
  'practice-suspended',
  // The same press must be able to go out again as it was.
  'no-answer',
];

/**
 * Whose each file is (FR-26). Whatever isn't the Patient's is blocked at once, and nobody can undo
 * that. The answers are only here, never in an address or in the storage of the browser.
 */
export function WrongPatientPage(props: WrongPatientPageProps) {
  const { practice, email, request, downloads, dayText, reload } = props;
  const { onChanged, onBlocked, onBack, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const id = useId();
  const title = useRef<HTMLHeadingElement>(null);
  const [answers, setAnswers] = useState<ReadonlyMap<string, FileAnswer>>(() => new Map());
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<Said>();
  /** What was sent last, for as long as nobody answered anything else. It counts once. */
  const last = useRef<ShownForBlocking>(undefined);
  /** Somebody pressed while missing files are being checked, which would be deleted. */
  const [isWarning, setWarning] = useState(false);
  useLayoutEffect(() => {
    title.current?.focus();
  }, []);

  const files = request.rounds.flatMap(({ files, round, receivedAt }) =>
    files.map((file) => ({ file, round, receivedAt })),
  );
  const ids = files.map(({ file }) => file.id);
  const isLooking = said !== undefined && !NOTHING_NEW.includes(said.why) && reload === 'loading';
  const additions = useAdditions(
    request.adding,
    said?.why === 'additions-running' && reload !== undefined,
    !busy && reload === undefined,
  );
  if (isWarning && !busy && !isLooking && !additions.isWarned) {
    // They have arrived or gone since.
    setWarning(false);
    setSaid({ why: 'additions-running' });
  }

  const patient = isolated(request.patient);
  const placeOf = (file: string) => `${id}-${file}`;
  const isBlocked = (file: string) => {
    const answer = answers.get(file);
    return answer !== undefined && answer !== 'THEIRS';
  };
  const wrong = files.filter(({ file }) => isBlocked(file.id));
  const kept = files.length - wrong.length;
  const address = request.moreFiles?.missing.length === 0 ? request.moreFiles.address : undefined;

  async function send() {
    const [newest] = request.rounds;
    const open = ids.filter((file) => !answers.has(file));
    // Nobody knows what became of the last press, so first it goes out again as it was.
    const before = said?.why === 'no-answer' ? last.current : undefined;
    if (!before) {
      if (open.length > 0) {
        setSaid({ why: 'unanswered', files: open });
        return;
      }
      if (wrong.length === 0) {
        setSaid({ why: 'nothing-to-block' });
        return;
      }
      if (additions.isWarned && !isWarning) {
        setSaid(undefined);
        setWarning(true);
        return;
      }
      if (!newest) {
        return;
      }
    }
    const shown: ShownForBlocking = before ?? {
      press: crypto.randomUUID(),
      newest: newest?.id ?? '',
      answers: files.map(({ file }) => ({
        file: file.id,
        answer: answers.get(file.id) ?? 'THEIRS',
      })),
      ...(address !== undefined && { address }),
      ...(additions.sentAt !== undefined && { endsAdditions: additions.sentAt }),
    };
    last.current = shown;
    additions.accept(additions.sentAt);
    const press = () => blockFiles(practice, request.id, email, shown);
    setBusy(true);
    setSaid(undefined);
    const answer = await press()
      .catch(press)
      .catch(() => ({ result: 'no-answer' }) as const);
    setBusy(false);
    switch (answer.result) {
      case 'done':
        onBlocked({
          answer: answer.answer,
          files: files.map(({ file }) => ({
            id: file.id,
            name: file.name,
            isKept: !isBlocked(file.id),
            hasVirus: file.blocked,
          })),
        });
        onChanged();
        break;
      case 'session-changed':
        setSaid({ why: 'no-answer' });
        onSessionChanged();
        break;
      default:
        setSaid({ why: answer.result });
        if (answer.result !== 'additions-running') {
          setWarning(false);
        }
        if (!NOTHING_NEW.includes(answer.result)) {
          onChanged();
        }
    }
  }

  const button = () => {
    const [one] = wrong;
    if (!one) {
      return t('wrong.block');
    }
    const names = { file: isolated(one.file.name), blocked: wrong.length, count: kept };
    if (kept === 0) {
      return wrong.length === 1
        ? t('wrong.blockOnly', names)
        : t('wrong.blockAll', { count: wrong.length });
    }
    return t(wrong.length === 1 ? 'wrong.blockOne' : 'wrong.blockSome', names);
  };
  const problem =
    !said || busy || isLooking || said.why === 'unanswered'
      ? undefined
      : said.why === 'additions-running' && additions.isWarned
        ? // The warning says it.
          undefined
        : t(`wrong.refused.${said.why}`, { patient });
  const open = said?.why === 'unanswered' ? said.files.filter((file) => !answers.has(file)) : [];
  return (
    <section aria-labelledby={RECORD} className="grid grid-cols-1 gap-3 wrap-anywhere">
      <h2 ref={title} id={RECORD} tabIndex={-1} className="text-lg font-bold">
        {t('wrong.title')}
      </h2>
      <p>
        {t('wrong.lookingFor', {
          patient,
          date: longDate(request.dateOfBirth, i18n.language),
        })}
      </p>
      <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('record.warning', { patient })}</p>
      <WhatHappens request={request} address={address} />
      {files.length === 0 && !busy && <p>{t('wrong.noFiles')}</p>}
      <ul className="grid w-full gap-3">
        {files.map(({ file, round, receivedAt }) => {
          const answer = answers.get(file.id);
          return (
            <li
              key={file.id}
              id={placeOf(file.id)}
              className="grid grid-cols-1 gap-2 rounded-xl border border-line px-4 py-3"
            >
              <OneFile {...{ file, round, request, downloads }} isHeading />
              <p className="text-soft">{t('wrong.receivedOn', { day: dayText(receivedAt) })}</p>
              <fieldset className="grid gap-3" data-unsaved={answer && ''}>
                <legend className="pb-2 font-semibold">
                  {t('wrong.question', { file: isolated(file.name) })}
                </legend>
                {ANSWERS.map((one) => (
                  <Radio
                    key={one}
                    group={placeOf(file.id)}
                    label={t(`wrong.answer.${one}`, { patient })}
                    checked={answer === one}
                    onChoose={() => {
                      if (!busy) {
                        setAnswers((before) => new Map(before).set(file.id, one));
                        last.current = undefined;
                        setSaid((before) => (before?.why === 'unanswered' ? before : undefined));
                      }
                    }}
                  />
                ))}
              </fieldset>
              <p aria-live="polite" className="font-semibold">
                {answer && t(answer === 'THEIRS' ? 'wrong.willBeKept' : 'wrong.willBeBlocked')}
              </p>
            </li>
          );
        })}
      </ul>
      {open.length > 0 && <Unanswered {...{ open, files, placeOf }} />}
      <Problem takesFocus text={problem} />
      {said && !NOTHING_NEW.includes(said.why) && reload === 'failed' && (
        <>
          <Problem text={t('sending.notLoaded')} />
          <TextButton label={t('sending.again')} onClick={onChanged} />
        </>
      )}
      <EndsAdding request={request} />
      <p className="font-semibold">{t('wrong.noUndo')}</p>
      {isWarning && additions.isWarned ? (
        <AdditionsWarning
          {...(address !== undefined && { newLinkFor: request.oldPractice.name })}
          busy={busy}
          isLooking={isLooking || additions.sentAt === undefined}
          onWait={onBack}
          onGoOn={() => void send()}
        />
      ) : (
        <>
          {files.length > 0 && (
            <MainButton
              label={busy ? t('wrong.busy') : button()}
              busy={busy || isLooking}
              onClick={() => void send()}
            />
          )}
          <TextButton label={t('wrong.back')} busy={busy} onClick={onBack} />
        </>
      )}
    </section>
  );
}

/** What blocking does, and how the right file comes. Something in the way never stops the blocking. */
function WhatHappens(props: { request: OpenedRequest; address: string | undefined }) {
  const { request, address } = props;
  const { t, i18n } = useTranslation();
  const reasonText = useReasonText(request);
  const practice = isolated(request.oldPractice.name);
  const { status, moreFiles, blocking } = request;
  const missing = moreFiles?.missing ?? [];
  const known = missing.filter((one) => i18n.exists(`missing.why.${one}`));
  const how =
    status === 'RECEIVED'
      ? address === undefined
        ? 'wrong.meansLater'
        : 'wrong.means'
      : status === 'CLOSED' || status === 'COMPLETE' || status === 'NOT_COLLECTED'
        ? 'wrong.meansEnded'
        : 'wrong.meansLink';
  return (
    <>
      <p>{t(how, { count: blocking?.keptDays ?? 0, practice })}</p>
      {status === 'RECEIVED' && address === undefined && known.length > 0 && (
        <ul className="list-disc pl-5">
          {known.map((one) => (
            <li key={one}>{reasonText(one)}</li>
          ))}
        </ul>
      )}
      {status === 'RECEIVED' && address !== undefined && <p>{t('wrong.newLink', { address })}</p>}
    </>
  );
}

interface UnansweredProps {
  open: readonly string[];
  files: readonly { file: { id: string; name: string } }[];
  placeOf: (file: string) => string;
}

/** Each of them leads to its question. */
function Unanswered({ open, files, placeOf }: UnansweredProps) {
  const { t } = useTranslation();
  const here = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    here.current?.focus();
  }, []);
  return (
    <div
      ref={here}
      role="alert"
      tabIndex={-1}
      className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need"
    >
      <p className="font-semibold">{t('wrong.unanswered')}</p>
      <ul className="list-disc pl-5">
        {files
          .filter(({ file }) => open.includes(file.id))
          .map(({ file }) => (
            <li key={file.id}>
              <TextButton
                label={isolated(file.name)}
                onClick={() => {
                  document.getElementById(placeOf(file.id))?.querySelector('input')?.focus();
                }}
              />
            </li>
          ))}
      </ul>
    </div>
  );
}
