import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findOwnPractice } from './api/practices';
import { keyOf, type OpenRequest } from './api/openRequests';
import { keepSlots, keptSlots } from './features/map/keptMap';
import type { Slots } from './features/map/layout';
import { MAP_BOX, type OnMap } from './features/map/look';
import { RequestMap } from './features/map/RequestMap';
import { EVERYTHING } from './features/needs-you/keptTask';
import { forgetPlace } from './features/requests/keptPlace';
import { FoundRequests } from './features/requests/FoundRequests';
import { RequestList } from './features/requests/RequestList';
import { SearchFields } from './features/requests/SearchFields';
import { useSearch } from './features/requests/useSearch';
import { useStatusText } from './features/requests/useStatusText';
import { IslandPanel } from './IslandPanel';
import { Page } from './layout/Page';
import { RequestPanel } from './RequestPanel';
import { heading, isFocusLost } from './shared/focus';
import { HideNames } from './shared/HideNames';
import { LINK } from './shared/link';
import { NoNewRequests, useNewRequestsStopped } from './shared/NoNewRequests';
import { PauseUpdates } from './shared/PauseUpdates';
import type { Status } from './shared/status';
import { useIsWide } from './shared/useIsWide';
import { useNoDrop } from './shared/useNoDrop';
import { WithUpdates } from './shared/WithUpdates';
import { useMapPanel } from './useMapPanel';
import { UnseenFailures, useUnseenFailures } from './OpenedRequest';

interface RequestMapPageProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  isPracticeAdmin: boolean;
  status: Status;
  onSessionChanged: () => void;
}

/** The open Requests as boats, or the list of the same ones where the Map has no room. */
export function RequestMapPage(props: RequestMapPageProps) {
  return (
    <WithUpdates>
      <MapOrList {...props} />
    </WithUpdates>
  );
}

function MapOrList(props: RequestMapPageProps) {
  const { practice, email, isPracticeAdmin, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const width = useIsWide();
  const { isWide, from, hadFocus } = width;
  const statusText = useStatusText();
  const { name, askAgain } = usePracticeName(practice);
  const whose = `${practice} ${email}`;
  const [slots] = useState(() => keptSlots(whose));
  const slotsRef = useRef<Slots>(slots);
  /** On the Map, while there is one. */
  const [requests, setRequests] = useState<OpenRequest[]>();
  /** To draw. Then there is a list in place of the Map. */
  const [areTooMany, setTooMany] = useState(false);
  const onShown = useCallback(
    (now: OpenRequest[] | undefined, isTooMany: boolean) => {
      setRequests(now);
      setTooMany(isTooMany);
      if (now) {
        keepSlots(whose, slotsRef.current);
      }
    },
    [whose],
  );
  const panel = useMapPanel(whose, requests !== undefined);
  const { request, entry, isOpen, close, closed } = panel;
  const { failures, forget } = useUnseenFailures();
  const { onOpen: openIt } = panel;
  const onOpen = useCallback(
    (place: OnMap) => {
      if (place.boat !== undefined) {
        // They see how it stands.
        forget(place.boat);
      }
      openIt(place);
    },
    [forget, openIt],
  );
  useNoDrop();
  /** How often what is beside the panel was refused. */
  const [refusals, setRefusals] = useState(0);
  const onRefused = useCallback(() => {
    setRefusals((before) => before + 1);
    onSessionChanged();
  }, [onSessionChanged]);
  useEffect(() => {
    if (isWide) {
      // Whoever comes back to the list later comes from here.
      forgetPlace();
    }
  }, [isWide]);
  useLayoutEffect(() => {
    // The other view is gone, with what had the keyboard. Once this one is loaded, it goes on there.
    if (hadFocus && isFocusLost()) {
      heading()?.focus();
    }
  }, [isWide, hadFocus]);
  const search = useSearch(practice, email);
  /**
   * Where somebody was last: at what had the keyboard when the width changed, or at what they closed. It
   * is over once they search, because its row is no longer where it was.
   */
  const [last, setLast] = useState({ width, closed, startAt: from });
  const isPast = search.asked !== undefined && last.startAt !== undefined;
  if (last.width !== width || last.closed !== closed || isPast) {
    const isClosedNow = last.closed !== closed && closed !== undefined;
    // On the Map, closing itself leads the keyboard back.
    const boat = isWide ? undefined : closed?.boat;
    const newest = isClosedNow ? boat : last.width === width ? last.startAt : from;
    setLast({ width, closed, startAt: search.asked ? undefined : newest });
  }
  const { startAt } = last;
  const list = (
    <RequestList
      practice={practice}
      email={email}
      list="OPEN"
      startAt={startAt}
      onSessionChanged={onRefused}
    />
  );
  /** Without room for both, there is only the panel until somebody closes it. */
  const isAlone = isOpen && !isWide;
  const isBeside = isOpen && isWide;
  return (
    <Page title={t('map.title')} isWidest {...status}>
      {!isAlone && (
        <p>
          {t(
            search.asked
              ? isWide
                ? 'search.onMap'
                : 'search.onNarrow'
              : isWide
                ? 'map.help'
                : 'map.narrow',
          )}
        </p>
      )}
      <NoNewRequests />
      <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
        <HideNames />
        <PauseUpdates />
        {!isStopped && (
          <Link to="/prepare" className={LINK}>
            {t('requests.start')}
          </Link>
        )}
        <Link to={EVERYTHING} className={LINK}>
          {t('needsYou.title')}
        </Link>
        <Link to="/requests" className={LINK}>
          {t('requests.title')}
        </Link>
      </div>
      {!isAlone && <SearchFields of={search} />}
      <UnseenFailures
        failures={failures}
        onOpen={(boat) => {
          const row = requests?.find(({ id }) => id === boat);
          onOpen({ boat, island: row && keyOf(row.oldPractice) });
        }}
        onForget={forget}
      />
      <div className={isBeside ? 'grid grid-cols-[minmax(0,1fr)_25rem] gap-5' : 'grid gap-5'}>
        {!isAlone && (
          <div
            id={MAP_BOX}
            className={`@container/beside relative grid min-w-0 content-start gap-5 ${isBeside ? 'overflow-x-auto' : ''}`}
          >
            {search.asked ? (
              <FoundRequests
                practice={practice}
                email={email}
                asked={search.asked}
                onSessionChanged={onRefused}
              />
            ) : isWide ? (
              <RequestMap
                {...{ practice, name, email, slotsRef, statusText, list, onShown, onOpen }}
                open={{ boat: request, island: entry }}
                startAt={startAt}
                onAsk={askAgain}
                onSessionChanged={onRefused}
              />
            ) : (
              list
            )}
          </div>
        )}
        {request !== undefined && (
          <RequestPanel
            // Nothing of one Request is ever shown for another.
            key={request}
            {...{ practice, request, email, isPracticeAdmin, requests, refusals }}
            isMapThere={isWide && !search.asked && !areTooMany}
            isBeside={isBeside}
            onRefused={onRefused}
            onIsland={(island) => {
              onOpen({ island });
            }}
            onClose={close}
            onSessionChanged={onSessionChanged}
          />
        )}
        {entry !== undefined && requests && (
          <IslandPanel
            key={entry}
            {...{ practice, entry, email, requests, statusText }}
            onOpen={(boat) => {
              onOpen({ boat, island: entry });
            }}
            onClose={close}
            onSessionChanged={onSessionChanged}
          />
        )}
      </div>
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

/**
 * Without an answer the island only says that it is the own practice. It is asked for again with the
 * next question about the Requests.
 */
function usePracticeName(practice: string) {
  const [name, setName] = useState<string>();
  const [tries, setTries] = useState(0);
  const hasFailed = useRef(false);
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      hasFailed.current = false;
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findOwnPractice(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setName(answer.name);
      } else {
        hasFailed.current = true;
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries]);
  const askAgain = useCallback(() => {
    if (hasFailed.current) {
      setTries((before) => before + 1);
    }
  }, []);
  return { name, askAgain };
}
