import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import type { OldPractice } from './api/directory';
import { findRequests, type OpenedBy, type OpenResult, type SigningPack } from './api/requests';
import { keptPanel } from './features/map/keptMap';
import { withNewestChecks } from './features/requests/checks';
import {
  canCorrect,
  draftOf,
  emptyForm,
  formAgain,
  formForAnother,
  formOf,
  toCorrect,
  type Draft,
} from './features/requests/form';
import { OldRequests, type OldRequest } from './features/requests/OldRequests';
import { RequestForm } from './features/requests/RequestForm';
import { SignedRequests } from './features/requests/SignedRequests';
import { Page } from './layout/Page';
import { OldPracticeSteps } from './OldPracticeSteps';
import { LINK } from './shared/link';
import { NoNewRequests, useNewRequestsStopped } from './shared/NoNewRequests';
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

type Way = 'prepare' | 'corrected' | 'another';

/**
 * What the page before this one gives: never anything about a Patient, because the browser keeps it.
 */
export interface PrepareStart {
  /** Chosen already, by this person. */
  oldPractice?: { entry: OldPractice; practice: string; email: string };
  /** It was prepared a moment ago. */
  isPrepared?: boolean;
  /** What it takes the place of. Nothing about their Patient. */
  old?: OldRequest[];
}

/**
 * A new one, or one that is there, or a corrected one in the place of one that is signed, or one for
 * another Old Practice. What the page before gave counts only once.
 */
export function Prepare({ way, ...props }: PrepareProps & { way: Way }) {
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
  const entries = chosen && isOwn ? [chosen.entry] : [];
  return pack ? (
    <SavedRequests
      key={pathname}
      {...props}
      pack={pack}
      way={way}
      isPrepared={start?.isPrepared === true}
      old={start?.old ?? []}
      chosen={entries}
    />
  ) : (
    <NewRequests key="new" {...props} chosen={entries} />
  );
}

function NewRequests({ chosen, ...props }: PrepareProps & { chosen: OldPractice[] }) {
  const [start] = useState(() => draftOf(emptyForm(chosen)));
  return <RequestSteps {...props} start={start} />;
}

type Found = Exclude<OpenResult<SigningPack>, { result: 'session-changed' }> | { result: 'failed' };

interface SavedRequestsProps extends PrepareProps {
  way: Way;
  isPrepared: boolean;
  old: OldRequest[];
  /** Only for the way to another one. */
  chosen: OldPractice[];
}

function SavedRequests(props: SavedRequestsProps & { pack: string }) {
  const { practice, email, pack, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('requests.limit');
  /** The form shows the Patient too, so it is an opening of each of its Requests. */
  const [page] = useState<OpenedBy>(() => ({ page: openedPage(pack), openedBy: email }));
  const [isPrepared] = useState(props.isPrepared);
  const [old] = useState(props.old);
  const [chosen] = useState(props.chosen);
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
    return (
      <OneOfThem {...props} isPrepared={isPrepared} old={old} chosen={chosen} found={found.shown} />
    );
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
      <Ways practice={practice} email={email} />
    </Page>
  );
}

function OneOfThem(props: SavedRequestsProps & { found: SigningPack }) {
  const { found, way, chosen, ...about } = props;
  // Until the signature, the form itself is corrected. What has ended is only shown.
  const isNew = way === 'corrected' && canCorrect(found);
  const isForAnother = way === 'another';
  const [start] = useState(() =>
    draftOf(
      isForAnother ? formForAnother(found, chosen) : isNew ? formAgain(found) : formOf(found),
    ),
  );
  if (isForAnother) {
    return <RequestSteps {...about} start={start} isForAnother />;
  }
  return (
    <RequestSteps {...about} start={start} {...(isNew ? { corrects: found } : { saved: found })} />
  );
}

interface RequestStepsProps extends PrepareProps {
  start: Draft;
  saved?: SigningPack;
  /** What is signed, and wrong. */
  corrects?: SigningPack;
  isPrepared?: boolean;
  /** With the details of a Patient whose Old Practice couldn't help, or whose Request has ended. */
  isForAnother?: boolean;
  old?: OldRequest[];
}

/** The form, or what was signed, and the look for an Old Practice. All that was typed stays here. */
function RequestSteps(props: RequestStepsProps) {
  const { practice, email, status, onSessionChanged, start, saved, isPrepared = false } = props;
  const { isForAnother = false } = props;
  const [corrects, setCorrects] = useState(props.corrects);
  /** Old ones that were closed, or are gone in another way. */
  const [gone, setGone] = useState<string[]>([]);
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [base, setBase] = useState(saved);
  const [draft, setDraft] = useState(start);
  const [isAdding, setAdding] = useState(false);
  const isStopped = useNewRequestsStopped();
  /** Once it was there, somebody can have typed something, so it stays. */
  const [wasOffered, setWasOffered] = useState(!isStopped);
  if (!isStopped && !wasOffered) {
    setWasOffered(true);
  }
  const [searched, setSearched] = useState('');
  const [news, setNews] = useState<Status>(isPrepared ? { status: t('request.prepared') } : {});
  /** Somebody changed it, and then it was signed. What they typed is for a new one. */
  const [isLate, setLate] = useState(false);
  const [saysLate, setSaysLate] = useState(false);
  const about = { practice, email, onSessionChanged };
  const isOpen = ({ id }: OldRequest) => !gone.includes(id);
  /** Those of the page before, which can be about an earlier correction. */
  const old = (props.old ?? []).filter(isOpen);
  /** With those that this corrected form takes the place of, once it is there. */
  const allOld = [
    ...old,
    ...(corrects ? toCorrect(corrects) : [])
      .map(({ id, reference, oldPractice, closing }) => ({
        ...{ id, reference, name: oldPractice.name, closing },
      }))
      .filter((one) => isOpen(one) && !old.some(({ id }) => id === one.id)),
  ];
  // An earlier try had prepared it already, so nothing leads to its own page.
  const isThere = !base && draft.exists?.why === 'form-used';
  const shown = status.status ? status : news;
  const toClose = (
    <OldRequests
      practice={practice}
      email={email}
      requests={isThere ? allOld : old}
      onGone={(id) => {
        setGone((before) => [...before, id]);
      }}
      onSessionChanged={onSessionChanged}
    />
  );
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
          const isChosen =
            draft.typed.oldPractices.some((one) => one.id === id) ||
            base?.requests.some((one) => one.status === 'COMPLETE' && one.oldPractice.id === id);
          if (isChosen) {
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
        {toClose}
        <SignedRequests
          {...about}
          pack={base}
          onChanged={(now, isSaved) => {
            setBase((before) => withNewestChecks(now, before));
            if (isSaved) {
              setSaysLate(false);
              // What they typed too late stays, with the appointment that is right now.
              const { appointment } = formOf(now);
              setDraft({ ...draft, typed: { ...draft.typed, appointment } });
            }
          }}
          onPart={(change) => {
            setBase((before) => before && change(before));
          }}
          onPrepare={() => {
            setCorrects(canCorrect(base) ? base : undefined);
            setBase(undefined);
            setNews({});
            // With what was typed last, also when it came too late.
            setDraft(draftOf(isLate ? draft.typed : formAgain(base)));
            setLate(false);
            setSaysLate(false);
          }}
        />
        <Ways practice={practice} email={email} />
      </Page>
    );
  }
  const isOffered = base !== undefined || wasOffered;
  return (
    <Page
      key={base ? 'form' : 'new'}
      title={t(
        base ? 'request.detailsTitle' : corrects ? 'request.correctedTitle' : 'request.title',
      )}
      {...shown}
    >
      {!base && <NoNewRequests />}
      {isOffered && (
        <p>
          {t(
            base
              ? 'request.waitingHelp'
              : corrects
                ? 'correct.help'
                : isForAnother
                  ? start.typed.oldPractices.length > 0
                    ? 'request.anotherSameHelp'
                    : 'request.anotherHelp'
                  : 'request.help',
          )}
        </p>
      )}
      {toClose}
      {isOffered && (
        <RequestForm
          {...about}
          base={base}
          corrects={corrects ? allOld.map(({ id }) => id) : []}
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
              const state: PrepareStart = {
                isPrepared: true,
                old: allOld,
              };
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
      )}
      <Ways practice={practice} email={email} />
    </Page>
  );
}

function Ways({ practice, email }: { practice: string; email: string }) {
  const { t } = useTranslation();
  const { pack } = useParams();
  return (
    <>
      {/* As it was, with what was open beside it. */}
      <Link to={keptPanel(`${practice} ${email}`, pack) ?? '/map'} className={LINK}>
        {t('map.title')}
      </Link>
      <Link to="/requests" className={LINK}>
        {t('requests.title')}
      </Link>
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </>
  );
}
