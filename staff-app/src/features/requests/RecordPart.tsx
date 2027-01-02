import {
  Fragment,
  useLayoutEffect,
  useRef,
  useState,
  type FocusEvent,
  type RefObject,
} from 'react';
import { useTranslation } from 'react-i18next';
import type { ReceivedRound } from '../../api/recordDownloads';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { heading } from '../../shared/focus';
import { isolated } from '../../shared/isolated';
import { Problem } from '../../shared/Problem';
import { RECORD } from '../../shared/places';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { AddingNews } from './Adding';
import { Incomplete } from './Incomplete';
import { OneFile } from './OneFile';
import { RightPatientPart } from './RightPatientPart';
import { useDayText } from './useDayText';
import { isPending, useDownloads } from './useDownloads';
import { useEndedText } from './useEndedText';
import type { Reload } from './WhoSigned';
import { WrongPatientPage } from './WrongPatientPage';
import { WrongPatientResult, type Blocked } from './WrongPatientResult';

interface RecordPartProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** Nobody may see whose it is. */
  isShort: boolean;
  onStarted: (file: string, firstDownloadedAt: string) => void;
  onChanged: () => void;
  reload: Reload;
  /** All are the Patient's, so every copy is being deleted. */
  onConfirmed: () => void;
  /** Nobody gets these any more. */
  onBlocked: (files: readonly string[]) => void;
  /** Left out when nobody can ask for more files now. */
  onAskForMore: (() => void) | undefined;
  onSessionChanged: () => void;
}

const NEED = 'rounded-xl bg-needbg px-4 py-3 text-need';

/**
 * The files that the practice has, to download them. What the check of a file found is only a hint:
 * it chooses nothing, hides nothing and never changes the order.
 */
export function RecordPart(props: RecordPartProps) {
  const { practice, email, request, isShort, onStarted, onChanged, reload } = props;
  const { onConfirmed, onBlocked, onAskForMore, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const sentText = useSentText(request);
  const dayText = useDayText(request.rounds.map(({ receivedAt }) => receivedAt));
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
  /** Somebody says whose each file is. */
  const [asksWhose, setAsksWhose] = useState(false);
  /** That question is closed again, and its button is there. */
  const [isBack, setBack] = useState(false);
  /** What was blocked here. Its names are nowhere else, and go with the other names. */
  const [blocked, setBlocked] = useState<Blocked>();
  if (isShort && blocked) {
    setBlocked(undefined);
  }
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
  if (asksWhose) {
    return (
      <WrongPatientPage
        {...{ practice, email, request, downloads, dayText, reload, onChanged, onSessionChanged }}
        onBlocked={(now) => {
          setAsksWhose(false);
          setBlocked(now);
          onBlocked(now.files.filter(({ isKept }) => !isKept).map(({ id }) => id));
        }}
        onBack={() => {
          setAsksWhose(false);
          setBack(true);
        }}
      />
    );
  }
  const result = blocked && (
    <WrongPatientResult
      blocked={blocked}
      request={request}
      onClose={() => {
        // The button is gone then.
        heading()?.focus();
        setBlocked(undefined);
      }}
    />
  );
  if (!newest) {
    return result ? (
      <>{result}</>
    ) : isConfirmed ? (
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
      {result}
      <section
        className="grid grid-cols-1 justify-items-start gap-3 wrap-anywhere"
        onFocus={keepsFocus}
      >
        <h2 id={RECORD} ref={title} tabIndex={-1} className="text-lg font-bold">
          {t('record.title', { patient })}
        </h2>
        <p>
          {t('record.born', { date: longDate(request.dateOfBirth, i18n.language) })}{' '}
          {isOnce && sentText(newest)}
        </p>
        <p className={NEED}>{t('record.warning', { patient })}</p>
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
                  <h3 className="font-bold">
                    {t('record.filesOf', { day: dayText(round.receivedAt) })}
                  </h3>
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
        {/* A server that is older than this page doesn't know it. */}
        {request.blocking && (
          <TextButton
            label={t('wrong.button', { count: rounds.flatMap((round) => round.files).length })}
            startsWithFocus={isBack}
            onClick={() => {
              setBack(false);
              setBlocked(undefined);
              setConfirmed(false);
              setAsksWhose(true);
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
