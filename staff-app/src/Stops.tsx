import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useParams } from 'react-router';
import { findStops, type PracticeStops, type StopKind } from './api/practiceStops';
import { ArrivalNumbers } from './features/practice-stops/ArrivalNumbers';
import { openStop, StopFacts } from './features/practice-stops/StopFacts';
import { StopStepForm } from './features/practice-stops/StopStepForm';
import { Page } from './layout/Page';
import { LINK } from './shared/link';
import { MainButton } from './shared/MainButton';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';

interface StopsProps {
  status: Status;
  onSessionChanged: () => void;
}

/** What to say after a press. Somebody can have changed it again before the answer was made. */
function whatHappened(kind: StopKind, now: PracticeStops) {
  const isOpen =
    openStop(now, kind === 'suspend' || kind === 'end' ? 'SUSPENDED' : 'NO_NEW_REQUESTS') !==
    undefined;
  if (kind === 'end' || kind === 'allowNew') {
    return isOpen ? 'stoppedAgain' : 'done';
  }
  return !isOpen ? 'overAgain' : now.isNew ? 'done' : 'wasThere';
}

/** Suspending one practice and stopping its new Requests, for the Super Admin. */
export function Stops(props: StopsProps) {
  const { practice = '' } = useParams();
  // Nothing of one practice stays on the page of another.
  return <StopsOf key={practice} practice={practice} {...props} />;
}

function StopsOf({ practice, status, onSessionChanged }: StopsProps & { practice: string }) {
  const { t } = useTranslation();
  const [found, setFound] = useState<PracticeStops>();
  const [problem, setProblem] = useState<'not-found' | 'load-failed'>();
  const [round, setRound] = useState(0);
  const [news, setNews] = useState<Status>({});
  const [asked, setAsked] = useState<{ kind: StopKind; about: PracticeStops }>();
  const [reasons, setReasons] = useState<Partial<Record<StopKind, string>>>({});
  const loadAgain = () => {
    setProblem(undefined);
    setFound(undefined);
    setRound(round + 1);
  };

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findStops(practice, signal).catch(() => 'load-failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        setProblem('load-failed');
        onSessionChanged();
      } else if (typeof answer === 'string') {
        setProblem(answer);
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, round, onSessionChanged]);

  if (asked) {
    const { kind, about } = asked;
    return (
      <Page key={kind} title={t(`stops.askTitle.${kind}`)} {...status}>
        <StopStepForm
          kind={kind}
          practice={about}
          reason={reasons[kind] ?? ''}
          onReason={(reason) => {
            setReasons({ ...reasons, [kind]: reason });
          }}
          onDone={(now) => {
            const what = whatHappened(kind, now);
            setFound(now);
            setAsked(undefined);
            setReasons({ ...reasons, [kind]: '' });
            setNews({
              status: t(what === 'done' ? `stops.done.${kind}` : `stops.${what}`, {
                name: now.name,
              }),
              statusKind: what === 'done' ? 'neutral' : 'problem',
            });
          }}
          onChanged={() => {
            setAsked(undefined);
            setNews({ status: t('stops.changed'), statusKind: 'problem' });
            loadAgain();
          }}
          onBack={(isUnsure) => {
            setAsked(undefined);
            if (isUnsure) {
              loadAgain();
            }
          }}
          onSessionChanged={onSessionChanged}
        />
      </Page>
    );
  }
  const texts = { 'not-found': t('people.notFound'), 'load-failed': t('stops.loadFailed') };
  return (
    <Page key="stops" title={t('stops.title')} {...(status.status ? status : news)}>
      {found ? (
        <>
          <StopFacts
            practice={found}
            onAsk={(kind) => {
              setNews({});
              setAsked({ kind, about: found });
            }}
          />
          <ArrivalNumbers practice={practice} onSessionChanged={onSessionChanged} />
        </>
      ) : (
        <>
          <p aria-live="polite">{!problem && t('stops.loading')}</p>
          <Problem text={problem && texts[problem]} />
          {problem === 'load-failed' && <MainButton label={t('stops.again')} onClick={loadAgain} />}
        </>
      )}
      <Link to="/practices" className={LINK}>
        {t('people.toPractices')}
      </Link>
    </Page>
  );
}
