import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useLocation, useParams } from 'react-router';
import { EVERYTHING, wayBack } from './features/needs-you/keptTask';
import { NeedsYouList } from './features/needs-you/NeedsYouList';
import { WHAT_TO_DO } from './features/needs-you/places';
import { FoundRequests } from './features/requests/FoundRequests';
import { RECORD } from './features/requests/places';
import { RequestList } from './features/requests/RequestList';
import { SearchFields } from './features/requests/SearchFields';
import { useSearch } from './features/requests/useSearch';
import { Page } from './layout/Page';
import { OpenedParts, useOpenedRequest } from './OpenedRequest';
import { heading, isFocusLost } from './shared/focus';
import { HideNames } from './shared/HideNames';
import { LINK } from './shared/link';
import { NoNewRequests, useNewRequestsStopped } from './shared/NoNewRequests';
import { PauseUpdates } from './shared/PauseUpdates';
import type { Status } from './shared/status';
import { WithUpdates } from './shared/WithUpdates';

interface RequestsProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  status: Status;
  onSessionChanged: () => void;
}

/** The open Requests of the practice, or the finished ones. */
export function AllRequests(props: RequestsProps & { list: 'OPEN' | 'FINISHED' }) {
  const { practice, email, list, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const isOpen = list === 'OPEN';
  const isStopped = useNewRequestsStopped();
  const search = useSearch(practice, email);
  /** The finished ones have none of their own, because this one finds them too. */
  const asked = isOpen ? search.asked : undefined;
  return (
    <WithUpdates key={list}>
      <Page title={t(isOpen ? 'requests.title' : 'requests.finishedTitle')} isWide {...status}>
        <p>{t(asked ? 'search.about' : isOpen ? 'requests.help' : 'requests.finishedHelp')}</p>
        <NoNewRequests />
        {!isStopped && (
          <Link to="/prepare" className={LINK}>
            {t('requests.start')}
          </Link>
        )}
        <Link to={EVERYTHING} className={LINK}>
          {t('needsYou.title')}
        </Link>
        {isOpen && (
          <Link to="/map" className={LINK}>
            {t('map.title')}
          </Link>
        )}
        <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
          <HideNames />
          {isOpen && <PauseUpdates />}
        </div>
        {isOpen && <SearchFields of={search} />}
        {asked ? (
          <FoundRequests
            practice={practice}
            email={email}
            asked={asked}
            onSessionChanged={onSessionChanged}
          />
        ) : (
          <RequestList
            practice={practice}
            email={email}
            list={list}
            onSessionChanged={onSessionChanged}
          />
        )}
        <Link to={isOpen ? '/requests/finished' : '/requests'} className={LINK}>
          {t(isOpen ? 'requests.finishedTitle' : 'requests.title')}
        </Link>
        <Link to="/" className={LINK}>
          {t('security.toHome')}
        </Link>
      </Page>
    </WithUpdates>
  );
}

/** What waits for whoever is signed in, or only whom to phone. */
export function NeedsYouPage(props: RequestsProps & { isCalls: boolean }) {
  const { practice, email, isCalls, status, onSessionChanged } = props;
  const { t } = useTranslation();
  return (
    <WithUpdates>
      <Page title={t('needsYou.title')} isWide {...status}>
        <NoNewRequests />
        <div className="flex flex-wrap items-center gap-x-6 gap-y-3">
          <HideNames />
          <PauseUpdates />
        </div>
        <NeedsYouList {...{ practice, email, isCalls, onSessionChanged }} recordPlace={RECORD} />
        <Link to="/map" className={LINK}>
          {t('map.title')}
        </Link>
        <Link to="/requests" className={LINK}>
          {t('requests.title')}
        </Link>
        <Link to="/" className={LINK}>
          {t('security.toHome')}
        </Link>
      </Page>
    </WithUpdates>
  );
}

interface OneRequestProps extends RequestsProps {
  isPracticeAdmin: boolean;
}

/** Nothing about the Patient is in the address or in the title, because the browser keeps both. */
export function OneRequest(props: OneRequestProps) {
  const { request = '' } = useParams();
  return <Opened key={request} {...props} request={request} />;
}

function Opened(props: OneRequestProps & { request: string }) {
  const { isPracticeAdmin, status, ...of } = props;
  const { t } = useTranslation();
  const opened = useOpenedRequest(of);
  const { news, tries, found } = opened;
  useStartAtPlace(found?.result === 'done');
  return (
    <Page
      title={t('requests.oneTitle')}
      step={String(tries)}
      isWide
      {...(status.status || !news ? status : { status: t('signedForm.news') })}
    >
      <OpenedParts of={opened} isPracticeAdmin={isPracticeAdmin} />
      <Link to={wayBack(`${props.practice} ${props.email}`)} className={LINK}>
        {t('needsYou.title')}
      </Link>
      <Link to={`/map/${props.request}`} className={LINK}>
        {t('map.title')}
      </Link>
      <Link to="/requests" className={LINK}>
        {t('requests.title')}
      </Link>
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

const PLACES: readonly string[] = [WHAT_TO_DO, RECORD];

/**
 * A task leads to one part of the page. The keyboard goes on there once it is loaded, unless somebody
 * went on by themselves. The address holds only the fixed name of the part.
 */
function useStartAtPlace(isThere: boolean) {
  const { hash } = useLocation();
  const isDone = useRef(false);
  useEffect(() => {
    if (!isThere || isDone.current) {
      return;
    }
    isDone.current = true;
    const place = hash.slice(1);
    if (PLACES.includes(place) && (isFocusLost() || document.activeElement === heading())) {
      document.getElementById(place)?.focus();
    }
  }, [isThere, hash]);
}
