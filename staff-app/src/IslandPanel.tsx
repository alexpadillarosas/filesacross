import { useCallback, useContext, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { isOnForm, type OpenRequest } from './api/openRequests';
import { findOldPractice, type Hidden, type OldPracticeOverview } from './api/oldPracticeCalls';
import { useBoatText, type StatusText } from './features/map/Boat';
import { boatsTo } from './features/map/layout';
import { MAP } from './features/map/look';
import { Panel } from './layout/Panel';
import type { PrepareStart } from './Prepare';
import { groupPhone } from './shared/phone';
import { Detail } from './shared/Detail';
import { LINK } from './shared/link';
import { isPlainPress } from './shared/plainPress';
import { useNewRequestsStopped } from './shared/NoNewRequests';
import { Problem } from './shared/Problem';
import { TextButton } from './shared/TextButton';
import { Updates } from './shared/updates';
import { useNamesHidden } from './shared/useNamesHidden';
import { usePlaceText } from './shared/usePlaceText';

interface IslandPanelProps {
  practice: string;
  /** The entry of the Old Practice in the Directory, or where a patient wrote it. */
  entry: string;
  /** Of whoever is signed in. */
  email: string;
  /** Every open Request of the practice, as the Map shows them. */
  requests: OpenRequest[];
  statusText: StatusText;
  onOpen: (request: string) => void;
  /** As the panel itself does, with the entry. */
  onClose: (island: string, from?: Element) => void;
  onSessionChanged: () => void;
}

/** One Old Practice with every open Request to it, wherever its boat is, and the way to a new one. */
export function IslandPanel(props: IslandPanelProps) {
  const { practice, entry, email, requests, statusText } = props;
  const { onOpen, onClose } = props;
  const { t } = useTranslation();
  const { areHidden } = useNamesHidden();
  const isStopped = useNewRequestsStopped();
  const placeText = usePlaceText();
  const boatText = useBoatText(statusText);
  const { overview, hidden, reload } = useOldPractice(props);
  const boats = boatsTo(entry, requests, areHidden);
  const now = overview?.oldPractice;
  const known = now ?? boats[0]?.request.oldPractice;
  /** The last name that was seen, because the last Request can go while this is open. */
  const [name, setName] = useState(known?.name);
  if (known && known.name !== name) {
    setName(known.name);
  }
  /** A patient typed it, so the Directory has nothing about it. */
  const isTyped = isOnForm(entry);
  /** Two entries were the same practice, and then this one is no longer chosen. */
  const chosen = now?.sameAs ? overview?.staying : now;
  /** Of the one that stayed, because the other number can be an old one. */
  const phone = (chosen ?? now)?.phone;
  const start: PrepareStart | undefined = chosen && {
    oldPractice: { entry: chosen, practice, email },
  };
  const close = useCallback(
    (from?: Element) => {
      onClose(entry, from);
    },
    [onClose, entry],
  );
  return (
    <Panel title={name ?? t('directory.entryTitle')} isBeside beside={MAP} onClose={close}>
      {known && <p>{placeText(known)}</p>}
      {isTyped && <p>{t('directory.asWritten')}</p>}
      <p aria-live="polite" className={overview || hidden || isTyped ? 'sr-only' : undefined}>
        {!overview && !hidden && !isTyped && t('requests.loading')}
      </p>
      {phone && (
        <dl>
          <Detail label={t('directory.field.phone')}>{groupPhone(phone)}</Detail>
        </dl>
      )}
      <p aria-live="polite">
        {boats.length > 0
          ? t('map.island.count', { count: boats.length })
          : hidden !== 'not-found' && t('map.island.none')}
      </p>
      {boats.length > 0 && (
        <ul className="grid gap-2">
          {boats.map((boat) => (
            <li key={boat.request.id} className="rounded-xl border border-line px-4 py-2">
              <Link
                to={`/map/${boat.request.id}`}
                replace
                className="block rounded py-1 wrap-anywhere text-act underline"
                onClick={(event) => {
                  if (isPlainPress(event)) {
                    onOpen(boat.request.id);
                  }
                }}
              >
                {boatText(boat)}
              </Link>
            </li>
          ))}
        </ul>
      )}
      <Problem
        text={
          !hidden
            ? undefined
            : t(
                hidden === 'failed'
                  ? overview
                    ? 'map.island.old'
                    : isStopped
                      ? 'map.island.failedStopped'
                      : 'map.island.failed'
                  : hidden === 'not-found'
                    ? 'map.island.notFound'
                    : `call.seen.${hidden}`,
              )
        }
      />
      {hidden === 'failed' && <TextButton label={t('call.again')} onClick={reload} />}
      {now?.sameAs && !isStopped && (
        <p>{chosen ? t('map.island.merged', chosen) : t('map.island.mergedElsewhere')}</p>
      )}
      {chosen?.rejected && <p>{t('requests.entryRejected')}</p>}
      {start && !isStopped && !chosen?.rejected && (
        <Link to="/prepare" state={start} className={LINK}>
          {t('map.island.start')}
        </Link>
      )}
    </Panel>
  );
}

type Why = Hidden | 'not-found' | 'failed';

/**
 * As the server knows it now, because the Map has neither its phone number nor its address. It is asked
 * for again when the Map has another answer, or when "Check now" had one, and so never more often.
 */
function useOldPractice(props: IslandPanelProps) {
  const { practice, entry, email, requests, onSessionChanged } = props;
  const { answers } = useContext(Updates);
  const [overview, setOverview] = useState<OldPracticeOverview>();
  const [hidden, setHidden] = useState<Why>();
  const [tries, setTries] = useState(0);
  useEffect(() => {
    if (isOnForm(entry)) {
      return;
    }
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findOldPractice(practice, entry, email, signal).catch(
        () => 'failed' as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setOverview(answer);
        setHidden(undefined);
      } else if (answer === 'session-changed') {
        setHidden('failed');
        onSessionChanged();
      } else {
        setHidden(answer);
        if (answer !== 'failed') {
          setOverview(undefined);
        }
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, entry, email, tries, requests, answers, onSessionChanged]);
  const reload = () => {
    setHidden(undefined);
    setTries((before) => before + 1);
  };
  return { overview, hidden, reload };
}
