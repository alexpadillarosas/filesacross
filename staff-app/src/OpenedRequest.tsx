import { useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { openRequest, type OpenedBy, type OpenedRequest, type OpenResult } from './api/requests';
import { notOpenedNow, onUnseenFailure, openedNow, type Opened } from './api/unseenFailures';
import { WhatToDo } from './features/needs-you/WhatToDo';
import {
  withDownload,
  withoutBlocked,
  withoutFiles,
  withPatientCheck,
  withSignerCheck,
} from './features/requests/checks';
import { AnswerPart } from './features/requests/AnswerPart';
import { BlockedPart } from './features/requests/BlockedPart';
import { FilesPart } from './features/requests/FilesPart';
import { LinkLock } from './features/requests/LinkLock';
import { LinkTime } from './features/requests/LinkTime';
import { isFromPublicPage } from './features/requests/form';
import { CheckFirst } from './features/requests/Missing';
import { MoreFilesPart } from './features/requests/MoreFilesPart';
import { NotesPart } from './features/requests/NotesPart';
import { PatientCheckPart } from './features/requests/PatientCheckPart';
import { EntryNews } from './features/requests/EntryNews';
import { SIGNING } from './features/requests/places';
import { PaperForm } from './features/requests/PaperForm';
import { RecordPart } from './features/requests/RecordPart';
import { ReopenRequest } from './features/requests/ReopenRequest';
import { roundOf } from './features/requests/round';
import { RequestFacts } from './features/requests/RequestFacts';
import { RequestHistory } from './features/requests/RequestHistory';
import { SignedFormFile } from './features/requests/SignedFormFile';
import { SendRequest } from './features/requests/SendRequest';
import { SigningForm } from './features/requests/SigningForm';
import { StopRequest } from './features/requests/StopRequest';
import { useStatusText } from './features/requests/useStatusText';
import { ViewedBy } from './features/requests/ViewedBy';
import { WhoSigned, type Reload } from './features/requests/WhoSigned';
import { WithoutNames } from './features/requests/withoutNames';
import { heading } from './shared/focus';
import { LINK } from './shared/link';
import { useNewRequestsStopped } from './shared/NoNewRequests';
import { openedPage } from './shared/openedPage';
import { isPlainPress } from './shared/plainPress';
import { Problem } from './shared/Problem';
import { TextButton } from './shared/TextButton';
import { Updates } from './shared/updates';
import { useLimitText } from './shared/useLimitText';

interface OpenedRequestProps {
  practice: string;
  request: string;
  /** Of whoever is signed in. */
  email: string;
  onSessionChanged: () => void;
}

type Found =
  Exclude<OpenResult<OpenedRequest>, { result: 'session-changed' }> | { result: 'failed' };

export const isEnded = ({ status }: OpenedRequest) => status === 'COMPLETE' || status === 'CLOSED';
/** Also once it is complete, somebody can ask for more files, and this check can be missing for that. */
const canCheckPatient = (shown: OpenedRequest) =>
  shown.canCheckPatient &&
  (!isEnded(shown) || shown.moreFiles?.missing.includes('PATIENT_CHECK') === true);

/** One Request that somebody opened, for its own page and for the panel beside the Map. */
export function useOpenedRequest(props: OpenedRequestProps) {
  const { practice, request, email, onSessionChanged } = props;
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
  const { tellChanged } = useContext(Updates);
  /** What is here can be old, and nobody pressed anything that says so itself. */
  const [isOld, setOld] = useState(false);
  const isOwn = useRef(false);
  /** The last question was because of something that was done here, and had no answer. */
  const hasOwnFailed = useRef(false);
  /** Nobody knows whether the server would still give it, so it is hidden until there is an answer. */
  const [isUnsure, setUnsure] = useState(false);
  /** It was there, and waited for a signature. */
  const waited = useRef(false);
  /** Somebody else changed it, or nobody knows. What failed here before is still the reason then. */
  const loadAgain = useCallback(() => {
    isOwn.current = hasOwnFailed.current;
    setReload('loading');
    setRound((before) => before + 1);
  }, []);
  /** Something on this page did, so everything else on it asks again too. */
  const onChanged = useCallback(() => {
    loadAgain();
    isOwn.current = true;
    tellChanged();
  }, [loadAgain, tellChanged]);
  const hide = useCallback(() => {
    setUnsure(true);
    loadAgain();
  }, [loadAgain]);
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
      const hasFailed = answer.result === 'failed';
      hasOwnFailed.current = hasFailed && isOwn.current;
      setReload(answer.result === 'done' ? undefined : 'failed');
      // Once it is old, only an answer changes that.
      setOld((before) => hasFailed && (before || !isOwn.current));
      if (!hasFailed) {
        setUnsure(false);
      }
      if (answer.result === 'session-changed') {
        // When the same person is still there, they can try again.
        setFound({ result: 'failed' });
        onSessionChanged();
      } else {
        if (answer.result === 'done') {
          const isSigned = answer.shown.signedForm !== undefined;
          if (waited.current && isSigned) {
            // The Map can know it before the form on this page has asked.
            const form = document.getElementById(SIGNING);
            const hadFocus = form?.contains(document.activeElement) ?? false;
            setNews((before) => before ?? { hadFocus });
          }
          waited.current = !isSigned && answer.shown.status === 'WAITING_FOR_SIGNATURE';
        }
        // What is there stays when it is only asked for again. The form asks later.
        setFound((before) => (hasFailed && before?.result === 'done' ? before : answer));
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, request, page, tries, round, onSessionChanged]);

  const shown = found?.result === 'done' ? found.shown : undefined;
  useOpenedNow(request, shown);

  /** What the server has just said about a part of it, until all of it is loaded again. */
  const onPart = (change: (before: OpenedRequest) => OpenedRequest) => {
    setFound((before) =>
      before?.result === 'done' ? { ...before, shown: change(before.shown) } : before,
    );
  };
  const again = useCallback(() => {
    isOwn.current = true;
    setFound(undefined);
    setTries((before) => before + 1);
  }, []);
  return {
    ...{ practice, request, email, onSessionChanged, page, found, tries, again },
    ...{ news, onSigned, onChanged, loadAgain, hide, isUnsure, reload, onPart },
    isOld: isOld && shown !== undefined,
  };
}

/** So that an action that fails after this is closed is known to be one that nobody saw. */
function useOpenedNow(request: string, shown: OpenedRequest | undefined): void {
  const own = useRef<Opened>(undefined);
  useEffect(() => {
    const now = openedNow(request);
    own.current = now;
    return () => {
      notOpenedNow(now);
    };
  }, [request]);
  const { pack, reference } = shown ?? {};
  useEffect(() => {
    if (own.current && pack !== undefined && reference !== undefined) {
      Object.assign(own.current, { pack, reference });
    }
  }, [request, pack, reference]);
}

interface UnseenFailure {
  request: string;
  reference: string;
}

/** The actions on this page that failed after their Request was closed, each Request once. */
export function useUnseenFailures() {
  const [failures, setFailures] = useState<UnseenFailure[]>([]);
  const forget = useCallback((request: string) => {
    setFailures((before) =>
      before.some((one) => one.request === request)
        ? before.filter((one) => one.request !== request)
        : before,
    );
  }, []);
  useEffect(
    () =>
      onUnseenFailure(({ request, reference = '' }) => {
        setFailures((before) => [
          ...before.filter((one) => one.request !== request),
          { request, reference },
        ]);
      }),
    [],
  );
  return { failures, forget };
}

interface UnseenFailuresProps {
  failures: UnseenFailure[];
  onOpen: (request: string) => void;
  onForget: (request: string) => void;
}

/** Its place is always there, so it is read aloud. It names nobody. */
export function UnseenFailures({ failures, onOpen, onForget }: UnseenFailuresProps) {
  const { t } = useTranslation();
  return (
    <div aria-live="polite" className={failures.length > 0 ? 'grid gap-3' : 'sr-only'}>
      {failures.map(({ request, reference }) => (
        <div key={request} className="flex flex-wrap items-center gap-x-6 gap-y-2">
          <p className="rounded-xl bg-needbg px-4 py-3">
            <Link
              to={`/map/${request}`}
              replace
              className="rounded py-1 text-need underline"
              onClick={(event) => {
                if (isPlainPress(event)) {
                  onOpen(request);
                }
              }}
            >
              {t('map.unseen.text', { reference })}
            </Link>
          </p>
          <TextButton
            label={t('map.unseen.dismiss')}
            onClick={() => {
              // The button is gone then.
              heading()?.focus();
              onForget(request);
            }}
          />
        </div>
      ))}
    </div>
  );
}

interface OpenedPartsProps {
  of: ReturnType<typeof useOpenedRequest>;
  isPracticeAdmin: boolean;
  /** Nobody may see whose it is. What says nothing about the Patient stays. */
  isShort?: boolean;
}

/**
 * Everything about it, and everything that somebody can do. An action stands here and nowhere else, so
 * that the page and the Map offer the same.
 */
export function OpenedParts({ of, isPracticeAdmin, isShort = false }: OpenedPartsProps) {
  const { found, again, isUnsure, reload, loadAgain } = of;
  const { t } = useTranslation();
  const limitText = useLimitText('requests.limit');
  /** Then they stay, only hidden, so that nothing is lost that somebody typed in one of them. */
  const [wasLong, setWasLong] = useState(!isShort);
  if (!isShort && !wasLong) {
    setWasLong(true);
  }
  const isStopped = useNewRequestsStopped();
  const showFirst = useContext(WithoutNames);
  /** Somebody writes what is missing in the files. Two buttons lead there. */
  const [asksForMore, setAsksForMore] = useState(false);
  /** Whether it was seen when it was signed. Whoever shows it later stays where they are. */
  const [wasSeen, setSeen] = useState<boolean>();
  if (wasSeen === undefined && of.news && found?.result === 'done' && found.shown.signedForm) {
    setSeen(!isShort && !isUnsure);
  }
  const statusText = useStatusText();
  const words = {
    form: t('requests.toForm'),
    corrected: t('request.correctedTitle'),
    status: found?.result === 'done' ? statusText(found.shown) : '',
  };
  const isLoading = !found || (isUnsure && reload === 'loading');
  const hasFailed = found?.result === 'failed' || (isUnsure && reload === 'failed');
  const problem = isLoading
    ? undefined
    : hasFailed
      ? t('requests.failed')
      : found.result === 'done'
        ? undefined
        : found.result === 'limit'
          ? limitText(found)
          : t(`requests.${found.result}`);
  return (
    <>
      <p aria-live="polite" className={isLoading ? undefined : 'sr-only'}>
        {isLoading && t('requests.loading')}
      </p>
      <Problem text={problem} />
      {!isLoading && hasFailed && (
        <TextButton label={t('directory.again')} onClick={isUnsure ? loadAgain : again} />
      )}
      {found?.result === 'done' &&
        partsOf({
          of,
          shown: found.shown,
          isPracticeAdmin,
          isShort,
          isStopped,
          words,
          wasSeen,
          showFirst,
          asksForMore,
          setAsksForMore,
        }).map(({ name, part }) => {
          const isAlwaysThere = WITHOUT_NAMES.has(name);
          const isHidden = isUnsure || (isShort && !isAlwaysThere);
          return (
            (isAlwaysThere || wasLong) && (
              <div key={name} className="contents" hidden={isHidden}>
                {part}
              </div>
            )
          );
        })}
    </>
  );
}

/**
 * Parts that never say whose the Request is, also while names are hidden. A new part isn't among them
 * until somebody has made sure of that, so it is hidden with the names.
 */
const WITHOUT_NAMES: ReadonlySet<string> = new Set([
  ...['facts', 'entry', 'form', 'answer', 'files', 'send', 'lock', 'corrected', 'signing', 'stop'],
  ...['linkTime', 'website', 'reopen', 'blocked'],
  // It leaves out the name and the number of whoever to phone, until somebody shows the details.
  'todo',
]);

interface PartsProps extends Required<OpenedPartsProps> {
  shown: OpenedRequest;
  isStopped: boolean;
  /** Of the two links, and how it stands. */
  words: { form: string; corrected: string; status: string };
  /** The Signed Form, when somebody signed it a moment ago. */
  wasSeen: boolean | undefined;
  /** Shows the details after all, while names are hidden. */
  showFirst: ((place: string) => void) | undefined;
  asksForMore: boolean;
  setAsksForMore: (asks: boolean) => void;
}

/** In the order of the page. */
function partsOf(props: PartsProps): { name: string; part: ReactNode }[] {
  const { of, shown, isPracticeAdmin, isShort, isStopped, words, wasSeen, showFirst } = props;
  const { asksForMore, setAsksForMore } = props;
  const { practice, request, email, onSessionChanged, page } = of;
  const { news, onSigned, onChanged, loadAgain, reload, onPart } = of;
  const { pack, status, signedForm, paperForm } = shown;
  const signed = signedForm ?? paperForm;
  /** What nearly every part needs. */
  const all = { practice, email, onChanged, reload, onSessionChanged };
  const round = roundOf(shown);
  /** Hidden with the names, because it says whose they are. */
  const record = {
    name: 'record',
    part: (
      <RecordPart
        {...{ ...all, isShort }}
        request={shown}
        onStarted={(file, at) => {
          onPart((before) => withDownload(before, file, at));
        }}
        onConfirmed={() => {
          onPart(withoutFiles);
          onChanged();
        }}
        onBlocked={(files) => {
          onPart((before) => withoutBlocked(before, files));
        }}
        onAskForMore={
          shown.moreFiles && !asksForMore
            ? () => {
                setAsksForMore(true);
              }
            : undefined
        }
      />
    ),
  };
  /** It names no file and no Patient, so it stays when names are hidden. */
  const blocked = { name: 'blocked', part: <BlockedPart {...all} request={shown} /> };
  /** As above: what somebody wrote can name the Patient. */
  const moreFiles = {
    name: 'moreFiles',
    part: (
      <MoreFilesPart
        {...{ ...all, isShort }}
        request={shown}
        isOpen={asksForMore}
        onOpen={setAsksForMore}
      />
    ),
  };
  const isArrived = status === 'RECEIVED';
  return [
    // Whoever opens it comes for the files.
    ...(isArrived ? [record, blocked, moreFiles] : []),
    {
      name: 'todo',
      part: (
        <WhatToDo
          key={round}
          {...all}
          request={shown}
          status={words.status}
          showFirst={showFirst}
          canAskForMore={!isShort && shown.moreFiles?.missing.length === 0}
        />
      ),
    },
    { name: 'facts', part: <RequestFacts request={shown} isShort={isShort} /> },
    { name: 'reopen', part: <ReopenRequest {...all} request={shown} /> },
    { name: 'entry', part: <EntryNews request={shown} /> },
    { name: 'website', part: status === 'NEW_FROM_WEBSITE' && <CheckFirst /> },
    {
      name: 'form',
      part: (
        <Link to={`/prepare/${pack}`} className={LINK}>
          {words.form}
        </Link>
      ),
    },
    { name: 'answer', part: <AnswerPart key={round} {...all} request={shown} /> },
    {
      name: 'files',
      part: <FilesPart request={shown} isRecordShown={!isShort && shown.rounds.length > 0} />,
    },
    ...(isArrived ? [] : [moreFiles]),
    { name: 'send', part: <SendRequest key={round} {...all} request={shown} /> },
    { name: 'lock', part: <LinkLock key={round} {...all} request={shown} /> },
    { name: 'linkTime', part: <LinkTime key={round} {...all} request={shown} /> },
    ...(isArrived ? [] : [record, blocked]),
    {
      name: 'patientCheck',
      part: (
        <PatientCheckPart
          {...all}
          pack={pack}
          packVersion={shown.packVersion}
          name={shown.patient}
          dateOfBirth={shown.dateOfBirth}
          isNotBelieved={shown.notBelieved}
          check={shown.patientCheck}
          canCheck={canCheckPatient(shown)}
          isSigned={status !== 'WAITING_FOR_SIGNATURE'}
          isFrozen={shown.frozen}
          signed={signedForm}
          onChecked={(now) => {
            onPart((before) => withPatientCheck(before, now));
          }}
        />
      ),
    },
    {
      name: 'corrected',
      part: status === 'READY_TO_SEND' && !isStopped && !isFromPublicPage(shown) && (
        <Link to={`/prepare/${pack}/corrected`} className={LINK}>
          {words.corrected}
        </Link>
      ),
    },
    {
      name: 'signing',
      part: status === 'WAITING_FOR_SIGNATURE' && (
        <SigningForm
          practice={practice}
          pack={pack}
          email={email}
          dateOfBirth={shown.dateOfBirth}
          someoneElseSigns={shown.someoneElseSigns}
          isFrozen={shown.frozen}
          patientEmail={shown.email}
          lastEmail={shown.lastEmail}
          onEmailed={loadAgain}
          isPatientChecked={shown.patientCheck?.state === 'RECORDED'}
          isShort={isShort}
          onSessionChanged={onSessionChanged}
          onSigned={onSigned}
        />
      ),
    },
    {
      name: 'paperForm',
      part: (
        <PaperForm
          {...{ practice, email, request: shown, onChanged, onSessionChanged }}
          onOld={loadAgain}
        />
      ),
    },
    {
      name: 'signedForm',
      part: signedForm && (
        <SignedFormFile
          practice={practice}
          pack={pack}
          email={email}
          reference={shown.reference}
          signed={signedForm}
          startsWithFocus={(news?.hadFocus && wasSeen) ?? false}
          onSessionChanged={onSessionChanged}
        />
      ),
    },
    {
      name: 'whoSigned',
      part: signed && (
        <WhoSigned
          {...all}
          pack={pack}
          signed={signed}
          {...(paperForm && { onPaper: request })}
          isEnded={isEnded(shown)}
          onChecked={(now) => {
            onPart((before) => withSignerCheck(before, now));
          }}
        />
      ),
    },
    { name: 'stop', part: <StopRequest key={round} {...all} request={shown} /> },
    {
      name: 'notes',
      part: <NotesPart {...all} page={page} request={shown} isPracticeAdmin={isPracticeAdmin} />,
    },
    {
      name: 'history',
      part: (
        <RequestHistory
          practice={practice}
          page={page}
          opened={shown}
          onSessionChanged={onSessionChanged}
        />
      ),
    },
    {
      name: 'viewedBy',
      part: isPracticeAdmin && (
        <ViewedBy
          practice={practice}
          email={email}
          request={request}
          onSessionChanged={onSessionChanged}
        />
      ),
    },
  ];
}
