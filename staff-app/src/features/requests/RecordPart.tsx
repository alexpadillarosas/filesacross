import {
  Fragment,
  useContext,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type FocusEvent,
  type RefObject,
} from 'react';
import { useTranslation } from 'react-i18next';
import type { ReceivedFile, ReceivedRound } from '../../api/recordDownloads';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { heading } from '../../shared/focus';
import { isolated } from '../../shared/isolated';
import { Problem } from '../../shared/Problem';
import { RECORD } from '../../shared/places';
import { sizeOf } from '../../shared/size';
import { TextButton } from '../../shared/TextButton';
import { dateOf, TimeZone } from '../../shared/times';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { AddingNews } from './Adding';
import { Incomplete } from './Incomplete';
import { RightPatientPart } from './RightPatientPart';
import { useDownloads } from './useDownloads';
import { useEndedText } from './useEndedText';
import type { Reload } from './WhoSigned';

interface RecordPartProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  onStarted: (file: string, firstDownloadedAt: string) => void;
  onChanged: () => void;
  reload: Reload;
  /** All are the Patient's, so every copy is being deleted. */
  onConfirmed: () => void;
  /** Left out when nobody can ask for more files now. */
  onAskForMore: (() => void) | undefined;
  onSessionChanged: () => void;
}

type Downloads = ReturnType<typeof useDownloads>;

const NEED = 'rounded-xl bg-needbg px-4 py-3 text-need';

/**
 * The files that the practice has, to download them. What the check of a file found is only a hint:
 * it chooses nothing, hides nothing and never changes the order.
 */
export function RecordPart(props: RecordPartProps) {
  const { practice, email, request, onStarted, onChanged, reload } = props;
  const { onConfirmed, onAskForMore, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const sentText = useSentText(request);
  const dayText = useDayText(request);
  const endedText = useEndedText();
  const downloads = useDownloads({
    ...{ practice, request: request.id, email, onStarted, onSessionChanged },
    onDone: onChanged,
  });
  const { allDone, isAllRunning, stateOf } = downloads;
  const { rounds, ended } = request;
  const files = rounds.flatMap((round) => round.files).filter(({ blocked }) => !blocked);
  const ids = files.map(({ id }) => id);
  const isOneRunning = ids.some((id) => isPending(stateOf(id)));
  const isGone = downloads.isGone(ids);
  const title = useRef<HTMLHeadingElement & HTMLDivElement>(null);
  const keepsFocus = useKeptFocus(title);
  /** Somebody confirmed the files that were here. */
  const [isConfirmed, setConfirmed] = useState(false);
  const [newest] = rounds;
  if (isConfirmed && newest) {
    setConfirmed(false);
  }
  /** It is there before it says something, so that it is read aloud. */
  const news = (
    <div aria-live="polite" className={isConfirmed ? undefined : 'sr-only'}>
      {isConfirmed && <p className="rounded-xl bg-okbg px-4 py-3 text-ok">{t('right.done')}</p>}
    </div>
  );
  if (!newest) {
    return isConfirmed ? (
      <>{news}</>
    ) : (
      isGone && (
        <div ref={title} tabIndex={-1}>
          <Problem text={t('record.gone')} />
        </div>
      )
    );
  }
  const patient = isolated(request.patient);
  const isOnce = rounds.length === 1;
  /** Nobody can open what is left, and nothing of it has to be checked any more. */
  const areAllBlocked = request.status === 'COMPLETE' && files.length === 0;
  const blocked = { count: rounds.flatMap((round) => round.files).length };
  /** What was deleted stands where it was, or somebody looks for it. */
  const all = [
    ...rounds.map((round) => ({ place: round.round, round, gone: undefined })),
    ...ended.map((gone) => ({ place: gone.round, round: undefined, gone })),
  ].sort((one, other) => other.place - one.place);
  const endText = ({ files, deletedOn }: ReceivedRound) => {
    const kind = files.every(({ blocked }) => blocked)
      ? 'right.endOfBlocked'
      : request.status === 'RECEIVED'
        ? 'right.end'
        : // Nobody can confirm them now.
          'right.endAnyway';
    return t(kind, { count: files.length, day: longDate(deletedOn, i18n.language) });
  };
  return (
    <>
      {news}
      <section
        className="grid grid-cols-1 justify-items-start gap-3 wrap-anywhere"
        onFocus={keepsFocus}
      >
        <h2 id={RECORD} ref={title} tabIndex={-1} className="text-lg font-bold">
          {areAllBlocked ? t('record.blockedTitle', blocked) : t('record.title', { patient })}
        </h2>
        {areAllBlocked ? (
          <p>{t('record.blockedHelp', blocked)}</p>
        ) : (
          <>
            <p>
              {t('record.born', { date: longDate(request.dateOfBirth, i18n.language) })}{' '}
              {isOnce && sentText(newest)}
            </p>
            <p className={NEED}>{t('record.warning', { patient })}</p>
          </>
        )}
        <Problem text={isGone ? t('record.gone') : undefined} />
        {ids.length > 1 && (
          <>
            <p className="text-soft">{t('record.several')}</p>
            <TextButton
              label={isAllRunning ? t('record.stop') : t('record.all', { count: ids.length })}
              busy={isOneRunning && !isAllRunning}
              onClick={() => {
                if (isAllRunning) {
                  downloads.stop();
                } else {
                  downloads.downloadAll(ids);
                }
              }}
            />
          </>
        )}
        <div aria-live="polite" className={allDone ? 'grid gap-3' : 'sr-only'}>
          {allDone && allDone.started > 0 && (
            <p>{t('record.allStarted', { count: allDone.started })}</p>
          )}
          {allDone && allDone.missing > 0 && (
            <p>{t('record.allMissing', { count: allDone.missing })}</p>
          )}
          {allDone?.isStoreDown && <p>{t('record.storeDown')}</p>}
        </div>
        {all.map(({ place, round, gone }) =>
          gone ? (
            <p key={`ended-${place}`} className={NEED}>
              {endedText(gone)}
            </p>
          ) : (
            <Fragment key={place}>
              {!isOnce && (
                <>
                  <h3 className="font-bold">{t('record.filesOf', { day: dayText(round) })}</h3>
                  <p>{sentText(round)}</p>
                </>
              )}
              <p>{endText(round)}</p>
              <Incomplete
                leftOut={round.leftOut}
                isOlder={rounds.some(
                  (other) => other.round > round.round && other.leftOut.length === 0,
                )}
              />
              {round === newest && <AddingNews request={request} />}
              {onAskForMore && round === newest && round.leftOut.length > 0 && (
                <TextButton label={t('more.button')} onClick={onAskForMore} />
              )}
              <ul className="grid w-full gap-3">
                {round.files.map((file) => (
                  <li
                    key={file.id}
                    className="grid grid-cols-1 gap-2 rounded-xl border border-line px-4 py-3"
                  >
                    <OneFile {...{ file, round: round.round, request, downloads }} />
                  </li>
                ))}
              </ul>
            </Fragment>
          ),
        )}
        {request.status === 'RECEIVED' && (
          <RightPatientPart
            {...{ practice, email, request, reload, onChanged, onSessionChanged }}
            isMissing={downloads.isMissing}
            onConfirmed={() => {
              setConfirmed(true);
              onConfirmed();
            }}
          />
        )}
      </section>
    </>
  );
}

/**
 * What had the focus can go when the page is loaded again. Then this has it, and not the whole page.
 * Once no file is left, the heading of the Request has it.
 */
function useKeptFocus(title: RefObject<HTMLElement | null>) {
  const last = useRef<Element>(undefined);
  useLayoutEffect(() => {
    if (last.current && !last.current.isConnected && document.activeElement === document.body) {
      (title.current ?? heading())?.focus();
      last.current = undefined;
    }
  });
  return ({ target }: FocusEvent) => {
    last.current = target;
  };
}

const isPending = (state: ReturnType<Downloads['stateOf']>) =>
  state?.is === 'waiting' || state?.is === 'asking';

/** The day on which some files came, or the moment when others came on the same day. */
function useDayText({ rounds }: OpenedRequest) {
  const { i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const momentText = useMomentText();
  const dayOf = ({ receivedAt }: ReceivedRound) => dateOf(receivedAt, i18n.language, timeZone);
  return (round: ReceivedRound) =>
    rounds.filter((other) => dayOf(other) === dayOf(round)).length > 1
      ? momentText(round.receivedAt)
      : dayOf(round);
}

/** Who sent it and when. Nothing about a kind that this page doesn't know yet. */
function useSentText({ oldPractice }: OpenedRequest) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  return ({ senderName, receivedAt, kind, forMore }: ReceivedRound) => {
    const sent = t('record.sent', {
      sender: isolated(senderName),
      practice: isolated(oldPractice.name),
      moment: momentText(receivedAt),
    });
    // After a question for more files, its sender said whether it is all of that.
    const called = `record.${forMore ? 'kindForMore' : 'kind'}.${kind ?? ''}`;
    return i18n.exists(called)
      ? `${sent} ${t(called as 'record.kindForMore.FULL', { practice: isolated(oldPractice.name) })}`
      : sent;
  };
}

interface OneFileProps {
  file: ReceivedFile;
  round: number;
  request: OpenedRequest;
  downloads: Downloads;
}

function OneFile({ file, round, request, downloads }: OneFileProps) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const limitText = useLimitText('record.limit');
  const check = useId();
  const { id, name, size, number, savedAs, compared, blocked, firstDownloadedAt } = file;
  const state = downloads.stateOf(id);
  const hint = `record.hint.${compared ?? ''}`;
  const problem =
    state?.is === 'limit'
      ? limitText(state)
      : state?.is === 'failed'
        ? t(`record.refused.${state.why}`)
        : undefined;
  return (
    <>
      <p>
        <bdi className="font-semibold">{name}</bdi> ({sizeOf(size, i18n.language)})
      </p>
      <p className="text-soft">
        {round > 1 ? t('record.laterNumber', { number, round }) : t('record.number', { number })}
      </p>
      {blocked ? (
        <p className={NEED}>
          {t('record.blocked')} {firstDownloadedAt && t('record.blockedLate')}
        </p>
      ) : (
        i18n.exists(hint) && (
          <p className={compared === 'MATCHED' ? undefined : NEED}>
            {t(hint as 'record.hint.NOT_FOUND', {
              patient: isolated(request.patient),
              practice: isolated(request.oldPractice.name),
            })}
          </p>
        )
      )}
      <p className="text-soft">
        {firstDownloadedAt
          ? t('record.downloaded', { moment: momentText(firstDownloadedAt) })
          : t('record.notYet')}
      </p>
      {!blocked && (
        <>
          <p className="text-soft">{t('record.savedAs', { name: savedAs })}</p>
          <p id={check}>{t('record.check')}</p>
          <TextButton
            label={t('record.download')}
            spoken={t('record.downloadFile', { file: isolated(name) })}
            busy={isPending(state)}
            describedBy={check}
            onClick={() => {
              downloads.download(id);
            }}
          />
          <p aria-live={state?.byAll ? 'off' : 'polite'}>
            {state?.is === 'started' && t('record.started', { name: savedAs })}
            {state?.is === 'waiting' && t('record.waiting')}
          </p>
          {state?.byAll && problem ? (
            // What is said at the end counts them.
            <p className={NEED}>{problem}</p>
          ) : (
            <Problem text={problem} />
          )}
        </>
      )}
    </>
  );
}
