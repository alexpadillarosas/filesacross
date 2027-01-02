import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  askedFilesOf,
  askForMoreFiles,
  LONGEST_MESSAGE,
  type MoreFilesResult,
  type ShownForMoreFiles,
} from '../../api/moreFiles';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { heading } from '../../shared/focus';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { AdditionsWarning, useAdditions } from './Adding';
import { MissingForOne } from './Missing';
import { OtherRequests } from './OtherRequests';
import type { Reload } from './WhoSigned';

interface AskProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** Nobody may see whose it is. */
  isShort: boolean;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

interface MoreFilesPartProps extends AskProps {
  /** Somebody is writing what is missing. */
  isOpen: boolean;
  /** Once it is closed, nothing that was typed is left. */
  onOpen: (isOpen: boolean) => void;
}

/**
 * Asks the Old Practice for what is missing (FR-26), and says what was asked for. That can name the
 * Patient, so it is only kept here, and it goes with the names.
 */
export function MoreFilesPart(props: MoreFilesPartProps) {
  const { request, isOpen, onOpen, onChanged, reload } = props;
  const { t } = useTranslation();
  /** The press that asked, for as long as the Old Practice has that to do. */
  const [done, setDone] = useState<string>();
  /** The question is closed, and its button is there again. */
  const [isBack, setBack] = useState(false);
  const place = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (isBack) {
      (place.current?.querySelector('button') ?? heading())?.focus();
    }
  }, [isBack]);
  useLayoutEffect(() => {
    // The button that was pressed is gone. Whoever is somewhere else meanwhile stays there.
    if (done !== undefined && document.activeElement === document.body) {
      heading()?.focus();
    }
  }, [done]);
  const { moreFiles, status } = request;
  const askedFiles = askedFilesOf(request);
  const isDone = done !== undefined;
  const mine = askedFiles.find(({ press }) => press === done);
  // Two buttons open the form, and what stood here is about the time before.
  const isNew = isOpen && (isDone || isBack);
  // Until the page is loaded again it doesn't know the own one yet.
  const isOver = mine !== undefined && !(mine.open && (status === 'SENT' || status === 'OPENED'));
  if (isNew || (isDone && isOver)) {
    setDone(undefined);
  }
  if (isNew && isBack) {
    setBack(false);
  }
  const open = askedFiles[0]?.open ? askedFiles[0] : undefined;
  const earlier = askedFiles.filter((one) => one !== open);
  const practice = isolated(request.oldPractice.name);
  const end = useCallback(
    (press: string) => {
      onOpen(false);
      setDone(press);
    },
    [onOpen],
  );
  return (
    <>
      <p aria-live="polite" className={isDone ? 'rounded-xl bg-okbg px-4 py-3 text-ok' : 'sr-only'}>
        {isDone && t('more.done', { practice })}
      </p>
      {isDone && reload === 'failed' && <NotLoaded onAgain={onChanged} />}
      {open && <Message asked={open} />}
      {moreFiles && !isOpen && (
        <div ref={place} className="justify-self-start">
          <TextButton
            label={t('more.button')}
            onClick={() => {
              onOpen(true);
            }}
          />
        </div>
      )}
      {isOpen && (
        <Ask
          {...props}
          onDone={end}
          onBack={() => {
            onOpen(false);
            setBack(true);
          }}
        />
      )}
      {earlier.length > 0 && (
        <details className="w-full">
          <summary className="cursor-pointer rounded font-semibold">
            {t('more.earlier', { count: earlier.length })}
          </summary>
          <div className="grid gap-3 pt-3">
            {earlier.map((one) => (
              <Message key={one.id} asked={one} />
            ))}
          </div>
        </details>
      )}
    </>
  );
}

function NotLoaded({ onAgain }: { onAgain: () => void }) {
  const { t } = useTranslation();
  return (
    <>
      <Problem text={t('sending.notLoaded')} />
      <TextButton label={t('sending.again')} onClick={onAgain} />
    </>
  );
}

/** With the press of it, and with how long the text was that was sent. */
type Outcome = (
  Exclude<MoreFilesResult, { result: 'done' | 'session-changed' }> | { result: 'failed' }
) & { press: string; count: number };

/** Whatever the page showed is still so after these. */
const NOTHING_NEW: readonly Outcome['result'][] = [
  'message-missing',
  'message-too-long',
  'temporarily-unavailable',
  'limit',
];

/** One step, without a second question: it says what will happen, and then it has happened. */
function Ask(props: AskProps & { onDone: (press: string) => void; onBack: () => void }) {
  const { practice, email, request, isShort, onChanged, reload, onSessionChanged } = props;
  const { onDone, onBack } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('sending.limit');
  const [typed, setTyped] = useState('');
  const [busy, setBusy] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  /** Of the text that is there now. Another text is another press. */
  const press = useRef<string>(undefined);
  const title = useRef<HTMLHeadingElement>(null);
  const id = useId();
  const { moreFiles, status, since, rounds, adding } = request;
  /** The server knows it before this page, and then the page is being loaded again. */
  const { isWarned, sentAt, accept } = useAdditions(
    adding,
    outcome?.result === 'additions-running' && reload !== undefined,
    !busy && reload === undefined,
  );
  const startsWithTitle = useRef(!isWarned);
  useLayoutEffect(() => {
    if (startsWithTitle.current) {
      title.current?.focus();
    }
  }, []);
  if (isShort && typed !== '') {
    // It can name the Patient, so it goes with the names. What comes of a press is still said.
    setTyped('');
    if (!busy) {
      setOutcome(undefined);
    }
  }
  /** No answer came, and now the page shows that it was asked for. */
  const found =
    outcome?.result === 'failed'
      ? askedFilesOf(request).find((one) => one.press === outcome.press)?.press
      : undefined;
  useEffect(() => {
    if (found !== undefined) {
      onDone(found);
    }
  }, [found, onDone]);

  async function send(shown: ShownForMoreFiles) {
    press.current ??= crypto.randomUUID();
    const mine = press.current;
    const message = typed.trim();
    const about = { press: mine, count: Array.from(message).length };
    const asked = { ...shown, ...(sentAt !== undefined && { endsAdditions: sentAt }) };
    accept(sentAt);
    const ask = () => askForMoreFiles(practice, request.id, email, asked, message, mine);
    setBusy(true);
    setOutcome(undefined);
    // Without an answer it can have been sent or not. The same press counts once, so it asks again.
    const answer = await ask()
      .catch(ask)
      .catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    if (answer.result === 'done') {
      onDone(mine);
      onChanged();
    } else if (answer.result === 'session-changed') {
      setOutcome({ result: 'failed', ...about });
      onSessionChanged();
    } else {
      setOutcome({ ...answer, ...about });
      if (!NOTHING_NEW.includes(answer.result)) {
        onChanged();
      }
    }
  }

  const name = isolated(request.oldPractice.name);
  let wrong: string | undefined;
  let problem: string | undefined;
  switch (outcome?.result) {
    case 'message-missing':
      wrong = t('more.missing');
      break;
    case 'message-too-long':
      wrong = t('more.tooLong', {
        most: LONGEST_MESSAGE.toLocaleString(i18n.language),
        count: outcome.count,
      });
      break;
    case 'limit':
      problem = limitText(outcome);
      break;
    case 'files-changed':
      problem = t(typed === '' ? 'more.filesChangedOnly' : 'more.filesChanged');
      break;
    case 'additions-running':
      // The warning says it. Without one, they have arrived or gone since.
      problem = isWarned ? undefined : t('more.additionsOver');
      break;
    case undefined:
      break;
    default:
      problem = outcome && t(`sending.refused.${outcome.result}`);
  }
  const isLooking = outcome !== undefined && reload === 'loading';
  const address = moreFiles?.missing.length === 0 ? moreFiles.address : undefined;
  const [lastAsked] = askedFilesOf(request);
  const shown =
    status && address
      ? {
          ...{ status, since, address },
          ...(moreFiles?.newest && { newest: moreFiles.newest }),
          ...(lastAsked && { asked: lastAsked.id }),
        }
      : undefined;
  /** What can still be downloaded. Nobody can confirm a blocked one. */
  const held = rounds.filter(({ files }) => files.some(({ blocked }) => !blocked));
  const [one] = held;
  return (
    <form
      noValidate
      aria-labelledby={id}
      className="grid w-full grid-cols-1 gap-3 rounded-xl border border-line px-4 py-3"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy && !isLooking && !isWarned && shown) {
          void send(shown);
        }
      }}
    >
      <h2 ref={title} id={id} tabIndex={-1} className="text-lg font-bold wrap-anywhere">
        {t('more.title', { practice: name })}
      </h2>
      <Problem takesFocus text={problem} />
      {outcome && reload === 'failed' && <NotLoaded onAgain={onChanged} />}
      {moreFiles && (
        <MissingForOne
          practice={practice}
          email={email}
          request={request}
          reasons={moreFiles.missing}
        />
      )}
      {(shown ?? typed) && (
        <TextArea
          label={t('more.field')}
          help={t('more.help', { practice: name })}
          value={typed}
          readOnly={busy}
          startsWithFocus={false}
          dir="auto"
          problem={wrong}
          onChange={(now) => {
            if (now !== typed) {
              press.current = undefined;
              setTyped(now);
              setOutcome(undefined);
            }
          }}
        />
      )}
      {shown && (
        <>
          <OtherRequests others={moreFiles?.others ?? []} />
          <p className="wrap-anywhere">{t('more.before', { address })}</p>
          {moreFiles?.confirmedOn && (
            <dl>
              <Detail label={t('sending.confirmedOn')}>
                {longDate(moreFiles.confirmedOn, i18n.language)}
              </Detail>
            </dl>
          )}
          {status === 'RECEIVED' && one && (
            <p>
              {t('more.held', { patient: isolated(request.patient) })}{' '}
              {held.length === 1
                ? t('more.deleted', { day: longDate(one.deletedOn, i18n.language) })
                : t('more.deletedEach')}
            </p>
          )}
          {moreFiles?.lastTime && <p>{t('more.lastTime')}</p>}
          {isWarned ? (
            <AdditionsWarning
              newLinkFor={request.oldPractice.name}
              busy={busy || isLooking}
              isLooking={sentAt === undefined}
              onWait={onBack}
              onGoOn={() => void send(shown)}
            />
          ) : (
            <div className="justify-self-start">
              <MainButton label={t(busy ? 'more.busy' : 'more.send')} busy={busy || isLooking} />
            </div>
          )}
        </>
      )}
      {!(shown && isWarned) && <TextButton label={t('more.back')} busy={busy} onClick={onBack} />}
    </form>
  );
}

/** Only ever text, whatever somebody typed. Each line has its own direction. */
function Message({ asked }: { asked: OpenedRequest['askedFiles'][number] }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const moment = momentText(asked.at);
  return (
    <div className="grid w-full gap-2 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <p className="font-semibold">
        {asked.by === undefined
          ? t('more.askedByNobody', { moment })
          : t('more.asked', { person: isolated(asked.by), moment })}
      </p>
      <p className="whitespace-pre-line [unicode-bidi:plaintext]">{asked.message}</p>
    </div>
  );
}
