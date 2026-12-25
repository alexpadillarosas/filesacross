import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import type { OldPractice } from './api/directory';
import { findRequests, type OpenedBy, type OpenResult, type SigningPack } from './api/requests';
import { draftOf, emptyForm, formAgain, formOf, type Draft } from './features/requests/form';
import { RequestForm } from './features/requests/RequestForm';
import { SignedRequests } from './features/requests/SignedRequests';
import { Page } from './layout/Page';
import { OldPracticeSteps } from './OldPracticeSteps';
import { LINK } from './shared/link';
import { openedPage } from './shared/openedPage';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { TextButton } from './shared/TextButton';
import { useLimitText } from './shared/useLimitText';

interface PrepareProps {
  practice: string;
  email: string;
  status: Status;
  onSessionChanged: () => void;
}

/**
 * What the page before this one gives: never anything about a Patient, because the browser keeps it.
 */
export interface PrepareStart {
  /** Chosen already, by this person. */
  oldPractice?: { entry: OldPractice; practice: string; email: string };
  /** It was prepared a moment ago. */
  isPrepared?: boolean;
}

/** A new one, or one that is there. What the page before gave counts only once. */
export function Prepare(props: PrepareProps) {
  const { pack } = useParams();
  const location = useLocation();
  const { pathname } = location;
  const start = location.state as PrepareStart | null;
  const navigate = useNavigate();
  useEffect(() => {
    if (start) {
      // So that neither a reload nor whoever signs in next finds it.
      void navigate(pathname, { replace: true, state: null });
    }
  }, [start, pathname, navigate]);
  const chosen = start?.oldPractice;
  const isOwn = chosen?.practice === props.practice && chosen.email === props.email;
  return pack ? (
    <SavedRequests key={pack} {...props} pack={pack} isPrepared={start?.isPrepared === true} />
  ) : (
    <NewRequests key="new" {...props} chosen={chosen && isOwn ? [chosen.entry] : []} />
  );
}

function NewRequests({ chosen, ...props }: PrepareProps & { chosen: OldPractice[] }) {
  const [start] = useState(() => draftOf(emptyForm(chosen)));
  return <RequestSteps {...props} start={start} />;
}

type Found = Exclude<OpenResult<SigningPack>, { result: 'session-changed' }> | { result: 'failed' };

function SavedRequests(props: PrepareProps & { pack: string; isPrepared: boolean }) {
  const { practice, email, pack, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('requests.limit');
  /** The form shows the Patient too, so it is an opening of each of its Requests. */
  const [page] = useState<OpenedBy>(() => ({ page: openedPage(pack), openedBy: email }));
  const [isPrepared] = useState(props.isPrepared);
  const [found, setFound] = useState<Found>();
  const [tries, setTries] = useState(0);
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findRequests(practice, pack, page, signal).catch(
        () => ({ result: 'failed' }) as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      if (answer.result === 'session-changed') {
        // When the same person is still there, they can try again.
        setFound({ result: 'failed' });
        onSessionChanged();
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, pack, page, tries, onSessionChanged]);
  if (found?.result === 'done') {
    return <OneOfThem {...props} isPrepared={isPrepared} found={found.shown} />;
  }
  const problem =
    found && (found.result === 'limit' ? limitText(found) : t(`request.${found.result}`));
  return (
    <Page key="loading" title={t('request.detailsTitle')} step={String(tries)} {...status}>
      <p aria-live="polite">{found ? undefined : t('request.loading')}</p>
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
      <Ways />
    </Page>
  );
}

function OneOfThem(props: PrepareProps & { found: SigningPack; isPrepared: boolean }) {
  const { found, isPrepared, ...about } = props;
  const [start] = useState(() => draftOf(formOf(found)));
  return <RequestSteps {...about} start={start} saved={found} isPrepared={isPrepared} />;
}

interface RequestStepsProps extends PrepareProps {
  start: Draft;
  saved?: SigningPack;
  isPrepared?: boolean;
}

/** The form, or what was signed, and the look for an Old Practice. All that was typed stays here. */
function RequestSteps(props: RequestStepsProps) {
  const { practice, email, status, onSessionChanged, start, saved, isPrepared = false } = props;
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [base, setBase] = useState(saved);
  const [draft, setDraft] = useState(start);
  const [isAdding, setAdding] = useState(false);
  const [searched, setSearched] = useState('');
  const [news, setNews] = useState<Status>(isPrepared ? { status: t('request.prepared') } : {});
  /** Somebody changed it, and then it was signed. What they typed is for a new one. */
  const [isLate, setLate] = useState(false);
  const [saysLate, setSaysLate] = useState(false);
  const about = { practice, email, onSessionChanged };
  const shown = status.status ? status : news;
  if (isAdding) {
    const toForm = (now: Status) => {
      setNews(now);
      setAdding(false);
    };
    return (
      <OldPracticeSteps
        {...about}
        status={status}
        searched={searched}
        onSearched={setSearched}
        onChosen={(entry) => {
          const { id, name, suburb, state } = entry;
          const place = t('directory.place', { name, suburb, state });
          const isThere =
            draft.typed.oldPractices.some((one) => one.id === id) ||
            base?.requests.some((one) => one.status === 'COMPLETE' && one.oldPractice.id === id);
          if (isThere) {
            toForm({ status: t('request.chosenBefore', { place }) });
            return;
          }
          setDraft({
            ...draft,
            // This form prepared something already, so what is sent now needs another ID.
            form: draft.exists?.why === 'form-used' ? crypto.randomUUID() : draft.form,
            typed: { ...draft.typed, oldPractices: [...draft.typed.oldPractices, entry] },
            wrong: draft.wrong.filter((one) => one !== 'OLD_PRACTICE_MISSING'),
            exists: undefined,
          });
          toForm({ status: t('request.chosen', { place }) });
        }}
      >
        <TextButton
          label={t('request.toForm')}
          onClick={() => {
            toForm({});
          }}
        />
      </OldPracticeSteps>
    );
  }
  if (base && base.state !== 'WAITING_FOR_SIGNATURE') {
    const late: Status = { status: t('request.signedMeanwhile'), statusKind: 'problem' };
    return (
      <Page
        key="signed"
        title={t('request.detailsTitle')}
        {...(status.status || !saysLate ? status : late)}
      >
        <SignedRequests
          {...about}
          pack={base}
          onChanged={(now, isSaved) => {
            setBase(now);
            if (isSaved) {
              setSaysLate(false);
              // What they typed too late stays, with the appointment that is right now.
              const { appointment } = formOf(now);
              setDraft({ ...draft, typed: { ...draft.typed, appointment } });
            }
          }}
          onPrepare={() => {
            setBase(undefined);
            setNews({});
            // With what was typed last, also when it came too late.
            setDraft(draftOf(isLate ? draft.typed : formAgain(base)));
            setLate(false);
            setSaysLate(false);
          }}
        />
        <Ways />
      </Page>
    );
  }
  return (
    <Page
      key={base ? 'form' : 'new'}
      title={t(base ? 'request.detailsTitle' : 'request.title')}
      {...shown}
    >
      <p>{t(base ? 'request.waitingHelp' : 'request.help')}</p>
      <RequestForm
        {...about}
        base={base}
        draft={draft}
        onDraft={setDraft}
        onAdd={() => {
          setAdding(true);
        }}
        onSaved={(now) => {
          setNews({});
          if (base) {
            setBase(now);
          } else {
            const state: PrepareStart = { isPrepared: true };
            void navigate(`/prepare/${now.id}`, { replace: true, state });
          }
        }}
        onNewer={(now) => {
          setNews({});
          setLate(now.state !== 'WAITING_FOR_SIGNATURE');
          setSaysLate(now.state !== 'WAITING_FOR_SIGNATURE');
          setBase(now);
        }}
      />
      <Ways />
    </Page>
  );
}

function Ways() {
  const { t } = useTranslation();
  return (
    <>
      <Link to="/requests" className={LINK}>
        {t('requests.title')}
      </Link>
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </>
  );
}
