import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useParams } from 'react-router';
import {
  openWaitingEntry,
  type EntryDecision,
  type LookAlike,
  type OpenedEntry,
} from './api/waitingEntries';
import { DecideEntry, wordOf } from './features/duplicates/DecideEntry';
import { WaitingEntries } from './features/duplicates/WaitingEntries';
import { WaitingEntryFacts } from './features/duplicates/WaitingEntryFacts';
import { Page } from './layout/Page';
import { LINK } from './shared/link';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { TextButton } from './shared/TextButton';

interface DuplicatesProps {
  status: Status;
  onSessionChanged: () => void;
}

/** The entries of the list of Old Practices that wait for the Super Admin. */
export function Duplicates({ status, onSessionChanged }: DuplicatesProps) {
  const { t } = useTranslation();
  return (
    <Page key="duplicates" title={t('duplicates.title')} {...status}>
      <WaitingEntries onSessionChanged={onSessionChanged} />
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

interface DuplicateProps extends DuplicatesProps {
  /** Of the Super Admin. */
  email: string;
}

/** One of them, and what the Super Admin decides about it. */
export function Duplicate(props: DuplicateProps) {
  const { entry = '' } = useParams();
  // Nothing of one entry stays on the page of another.
  return <DuplicateOf key={entry} entry={entry} {...props} />;
}

/** What somebody wants to decide, before they say that they are sure. */
interface Asked {
  decision: EntryDecision;
  /** The entry that would stay. */
  staying?: LookAlike;
}

function DuplicateOf({
  entry,
  email,
  status,
  onSessionChanged,
}: DuplicateProps & { entry: string }) {
  const { t } = useTranslation();
  const [found, setFound] = useState<OpenedEntry>();
  const [problem, setProblem] = useState<'not-found' | 'loadFailed'>();
  const [round, setRound] = useState(0);
  const [news, setNews] = useState<Status>({});
  const [asked, setAsked] = useState<Asked>();
  /** The IDs of all that this page has shown beside it, also those that a search found. */
  const [seen, setSeen] = useState<string[]>([]);
  const addSeen = useCallback((others: LookAlike[]) => {
    setSeen((before) => [
      ...new Set([...before, ...others.map(({ oldPractice }) => oldPractice.id)]),
    ]);
  }, []);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await openWaitingEntry(entry, signal).catch(() => 'loadFailed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setFound(answer);
        addSeen(answer.similar);
      } else if (answer === 'session-changed') {
        setProblem('loadFailed');
        onSessionChanged();
      } else {
        setProblem(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [entry, round, addSeen, onSessionChanged]);

  const reload = () => {
    setAsked(undefined);
    setFound(undefined);
    setProblem(undefined);
    setRound((before) => before + 1);
  };

  const waiting = found?.entry;
  if (waiting && asked) {
    const word = wordOf(asked.decision, found.similar);
    return (
      <Page key={asked.decision} title={t(`duplicates.askTitle.${word}`)} isWide {...status}>
        <DecideEntry
          email={email}
          entry={waiting}
          staying={asked.staying}
          decision={asked.decision}
          similar={found.similar}
          shown={seen}
          onDone={() => {
            setNews({ status: t(`duplicates.done.${word}`) });
            reload();
          }}
          onSimilar={(similar, more) => {
            setNews({ status: t('duplicates.refused.entry-similar'), statusKind: 'problem' });
            setFound({ ...found, similar, more });
            addSeen(similar);
            setAsked(undefined);
          }}
          onOutdated={(why) => {
            setNews({ status: t(`duplicates.refused.${why}`), statusKind: 'problem' });
            reload();
          }}
          onBack={() => {
            setAsked(undefined);
          }}
          onSessionChanged={onSessionChanged}
        />
      </Page>
    );
  }
  return (
    <Page
      key="entry"
      title={t('duplicates.decideTitle')}
      isWide
      {...(status.status ? status : news)}
    >
      <p aria-live="polite" className={found && 'sr-only'}>
        {!found && !problem && t('duplicates.loading')}
      </p>
      <Problem text={problem && t(`duplicates.${problem}`)} />
      {problem === 'loadFailed' && <TextButton label={t('directory.again')} onClick={reload} />}
      {waiting && (
        <WaitingEntryFacts
          entry={waiting}
          similar={found.similar}
          more={found.more}
          onAsk={(decision, staying) => {
            setNews({});
            setAsked({ decision, ...(staying && { staying }) });
          }}
          onSeen={addSeen}
          onDecided={reload}
          onSessionChanged={onSessionChanged}
        />
      )}
      {found?.decision && (
        <p>
          {t(`duplicates.decided.${found.decision}`, {
            name: found.staying?.name,
            suburb: found.staying?.suburb,
          })}
        </p>
      )}
      <Link to="/duplicates" className={LINK}>
        {t('duplicates.title')}
      </Link>
    </Page>
  );
}
