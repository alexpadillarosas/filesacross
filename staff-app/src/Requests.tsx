import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useParams } from 'react-router';
import { openRequest, type OpenedBy, type OpenedRequest, type OpenResult } from './api/requests';
import { withPatientCheck, withSignerCheck } from './features/requests/checks';
import { AnswerPart } from './features/requests/AnswerPart';
import { LinkLock } from './features/requests/LinkLock';
import { NotesPart } from './features/requests/NotesPart';
import { PatientCheckPart } from './features/requests/PatientCheckPart';
import { EntryNews } from './features/requests/EntryNews';
import { FoundRequests } from './features/requests/FoundRequests';
import { RequestFacts } from './features/requests/RequestFacts';
import { RequestHistory } from './features/requests/RequestHistory';
import { RequestList } from './features/requests/RequestList';
import { SignedFormFile } from './features/requests/SignedFormFile';
import { SearchFields } from './features/requests/SearchFields';
import { SendRequest } from './features/requests/SendRequest';
import { SigningForm } from './features/requests/SigningForm';
import { StopRequest } from './features/requests/StopRequest';
import { useSearch } from './features/requests/useSearch';
import { ViewedBy } from './features/requests/ViewedBy';
import { WhoSigned, type Reload } from './features/requests/WhoSigned';
import { Page } from './layout/Page';
import { HideNames } from './shared/HideNames';
import { LINK } from './shared/link';
import { NoNewRequests, useNewRequestsStopped } from './shared/NoNewRequests';
import { openedPage } from './shared/openedPage';
import { PauseUpdates } from './shared/PauseUpdates';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { TextButton } from './shared/TextButton';
import { useLimitText } from './shared/useLimitText';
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

interface OneRequestProps extends RequestsProps {
  isPracticeAdmin: boolean;
}

/** Nothing about the Patient is in the address or in the title, because the browser keeps both. */
export function OneRequest(props: OneRequestProps) {
  const { request = '' } = useParams();
  return <Opened key={request} {...props} request={request} />;
}

type Found =
  Exclude<OpenResult<OpenedRequest>, { result: 'session-changed' }> | { result: 'failed' };

const isEnded = ({ status }: OpenedRequest) => status === 'COMPLETE' || status === 'CLOSED';

function Opened(props: OneRequestProps & { request: string }) {
  const { practice, request, email, isPracticeAdmin, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('requests.limit');
  const isStopped = useNewRequestsStopped();
  const [page] = useState<OpenedBy>(() => ({
    page: openedPage(request),
    openedBy: email,
  }));
  const [found, setFound] = useState<Found>();
  const [tries, setTries] = useState(0);
  /** Signed while this page was open. */
  const [news, setNews] = useState<{ hadFocus: boolean }>();
  const [round, setRound] = useState(0);
  const [reload, setReload] = useState<Reload>();
  const onChanged = useCallback(() => {
    setReload('loading');
    setRound((before) => before + 1);
  }, []);
  const onSigned = useCallback(
    (hadFocus: boolean) => {
      setNews({ hadFocus });
      onChanged();
    },
    [onChanged],
  );
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await openRequest(practice, request, page, signal).catch(
        () => ({ result: 'failed' }) as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      setReload(answer.result === 'done' ? undefined : 'failed');
      if (answer.result === 'session-changed') {
        // When the same person is still there, they can try again.
        setFound({ result: 'failed' });
        onSessionChanged();
      } else {
        // What is there stays when it is only asked for again. The form asks later.
        setFound((before) =>
          answer.result === 'failed' && before?.result === 'done' ? before : answer,
        );
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, request, page, tries, round, onSessionChanged]);

  /** What the server has just said about a part of it, until all of it is loaded again. */
  const onPart = (change: (before: OpenedRequest) => OpenedRequest) => {
    setFound((before) =>
      before?.result === 'done' ? { ...before, shown: change(before.shown) } : before,
    );
  };
  const problem =
    found && found.result !== 'done'
      ? found.result === 'limit'
        ? limitText(found)
        : t(`requests.${found.result}`)
      : undefined;
  return (
    <Page
      title={t('requests.oneTitle')}
      step={String(tries)}
      isWide
      {...(status.status || !news ? status : { status: t('signedForm.news') })}
    >
      <p aria-live="polite" className={found && 'sr-only'}>
        {found ? undefined : t('requests.loading')}
      </p>
      <Problem text={problem} />
      {found?.result === 'failed' && (
        <TextButton
          label={t('directory.again')}
          onClick={() => {
            setFound(undefined);
            setTries(tries + 1);
          }}
        />
      )}
      {found?.result === 'done' && (
        <>
          <RequestFacts request={found.shown} />
          <EntryNews request={found.shown} />
          <Link to={`/prepare/${found.shown.pack}`} className={LINK}>
            {t('requests.toForm')}
          </Link>
          <AnswerPart
            practice={practice}
            email={email}
            request={found.shown}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          <SendRequest
            practice={practice}
            email={email}
            request={found.shown}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          <LinkLock
            practice={practice}
            email={email}
            request={found.shown}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          <PatientCheckPart
            practice={practice}
            pack={found.shown.pack}
            packVersion={found.shown.packVersion}
            name={found.shown.patient}
            dateOfBirth={found.shown.dateOfBirth}
            isNotBelieved={found.shown.notBelieved}
            email={email}
            check={found.shown.patientCheck}
            canCheck={found.shown.canCheckPatient && !isEnded(found.shown)}
            isSigned={found.shown.status !== 'WAITING_FOR_SIGNATURE'}
            onChecked={(now) => {
              onPart((before) => withPatientCheck(before, now));
            }}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          {found.shown.status === 'READY_TO_SEND' && !isStopped && (
            <Link to={`/prepare/${found.shown.pack}/corrected`} className={LINK}>
              {t('request.correctedTitle')}
            </Link>
          )}
          {found.shown.status === 'WAITING_FOR_SIGNATURE' && (
            <SigningForm
              practice={practice}
              pack={found.shown.pack}
              email={email}
              dateOfBirth={found.shown.dateOfBirth}
              someoneElseSigns={found.shown.someoneElseSigns}
              isPatientChecked={found.shown.patientCheck?.state === 'RECORDED'}
              onSessionChanged={onSessionChanged}
              onSigned={onSigned}
            />
          )}
          {found.shown.signedForm && (
            <>
              <SignedFormFile
                practice={practice}
                pack={found.shown.pack}
                email={email}
                reference={found.shown.reference}
                signed={found.shown.signedForm}
                startsWithFocus={news?.hadFocus ?? false}
                onSessionChanged={onSessionChanged}
              />
              <WhoSigned
                practice={practice}
                pack={found.shown.pack}
                email={email}
                signed={found.shown.signedForm}
                isEnded={isEnded(found.shown)}
                onChecked={(now) => {
                  onPart((before) => withSignerCheck(before, now));
                }}
                onChanged={onChanged}
                reload={reload}
                onSessionChanged={onSessionChanged}
              />
            </>
          )}
          <StopRequest
            practice={practice}
            email={email}
            request={found.shown}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          <NotesPart
            practice={practice}
            page={page}
            request={found.shown}
            isPracticeAdmin={isPracticeAdmin}
            onChanged={onChanged}
            reload={reload}
            onSessionChanged={onSessionChanged}
          />
          <RequestHistory
            key={found.shown.history[0]?.id}
            practice={practice}
            page={page}
            opened={found.shown}
            onSessionChanged={onSessionChanged}
          />
          {isPracticeAdmin && (
            <ViewedBy
              practice={practice}
              email={email}
              request={request}
              onSessionChanged={onSessionChanged}
            />
          )}
        </>
      )}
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
  );
}
