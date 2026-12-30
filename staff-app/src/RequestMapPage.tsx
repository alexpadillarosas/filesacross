import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findOwnPractice } from './api/practices';
import type { Slots } from './features/map/layout';
import { RequestMap } from './features/map/RequestMap';
import { forgetPlace } from './features/requests/keptPlace';
import { FoundRequests } from './features/requests/FoundRequests';
import { RequestList } from './features/requests/RequestList';
import { SearchFields } from './features/requests/SearchFields';
import { useSearch } from './features/requests/useSearch';
import { useStatusText } from './features/requests/useStatusText';
import { Page } from './layout/Page';
import { heading, isFocusLost } from './shared/focus';
import { HideNames } from './shared/HideNames';
import { LINK } from './shared/link';
import { NoNewRequests, useNewRequestsStopped } from './shared/NoNewRequests';
import { PauseUpdates } from './shared/PauseUpdates';
import type { Status } from './shared/status';
import { useIsWide } from './shared/useIsWide';
import { WithUpdates } from './shared/WithUpdates';

interface RequestMapPageProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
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
  const { practice, email, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const width = useIsWide();
  const { isWide, from, hadFocus } = width;
  const statusText = useStatusText();
  const { name, askAgain } = usePracticeName(practice);
  const slotsRef = useRef<Slots>(new Map());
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
  /** Its row is no longer where somebody was, because they searched after it. */
  const [past, setPast] = useState<typeof width>();
  if (search.asked && past !== width) {
    setPast(width);
  }
  const startAt = past === width ? undefined : from;
  const list = (
    <RequestList
      practice={practice}
      email={email}
      list="OPEN"
      startAt={startAt}
      onSessionChanged={onSessionChanged}
    />
  );
  return (
    <Page title={t('map.title')} isWidest {...status}>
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
      <NoNewRequests />
      <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
        <HideNames />
        <PauseUpdates />
        {!isStopped && (
          <Link to="/prepare" className={LINK}>
            {t('requests.start')}
          </Link>
        )}
        <Link to="/requests" className={LINK}>
          {t('requests.title')}
        </Link>
      </div>
      <SearchFields of={search} />
      {search.asked ? (
        <FoundRequests
          practice={practice}
          email={email}
          asked={search.asked}
          onSessionChanged={onSessionChanged}
        />
      ) : isWide ? (
        <RequestMap
          {...{ practice, name, email, slotsRef, statusText, list, onSessionChanged }}
          startAt={startAt}
          onAsk={askAgain}
        />
      ) : (
        list
      )}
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
