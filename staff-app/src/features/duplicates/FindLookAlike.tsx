import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { searchLookAlikes, type FoundLookAlikes, type LookAlike } from '../../api/waitingEntries';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { LookAlikes } from './LookAlikes';

interface FindLookAlikeProps {
  /** The one that waits. */
  entry: string;
  onChoose: (one: LookAlike) => void;
  /** What it shows. */
  onSeen: (others: LookAlike[]) => void;
  onDecided: () => void;
  onSessionChanged: () => void;
}

/** For an entry that looks like none, because of unusual letters or another name for one place. */
export function FindLookAlike({
  entry,
  onChoose,
  onSeen,
  onDecided,
  onSessionChanged,
}: FindLookAlikeProps) {
  const { t } = useTranslation();
  const [typed, setTyped] = useState('');
  const [found, setFound] = useState<FoundLookAlikes | 'failed'>();
  const [busy, setBusy] = useState(false);
  const closed = useRef<AbortController>(undefined);
  useEffect(() => {
    const closing = new AbortController();
    closed.current = closing;
    return () => {
      closing.abort();
    };
  }, []);

  async function search() {
    const closing = closed.current;
    if (!closing) {
      return;
    }
    setBusy(true);
    setFound(undefined);
    const signal = AbortSignal.any([closing.signal, AbortSignal.timeout(20_000)]);
    const answer = await searchLookAlikes(entry, typed, signal).catch(() => 'failed' as const);
    if (closing.signal.aborted) {
      return;
    }
    setBusy(false);
    if (answer === 'not-found') {
      onDecided();
      return;
    }
    if (answer === 'session-changed') {
      onSessionChanged();
    }
    if (typeof answer === 'object') {
      onSeen(answer.entries);
    }
    setFound(typeof answer === 'object' ? answer : 'failed');
  }

  const news = () => {
    if (typeof found !== 'object') {
      return undefined;
    }
    if (found.tooShort) {
      return t('directory.too-short');
    }
    if (found.tooLong) {
      return t('directory.too-long');
    }
    const count = found.entries.length;
    if (found.more) {
      return t('directory.more', { count });
    }
    return count === 0 ? t('directory.none') : t('directory.found', { count });
  };
  return (
    <section className="grid gap-3">
      <h2 className="text-lg font-bold">{t('duplicates.find')}</h2>
      <form
        role="search"
        noValidate
        className="grid gap-3"
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) {
            void search();
          }
        }}
      >
        <Field
          kind="text"
          label={t('directory.search')}
          autoComplete="off"
          value={typed}
          readOnly={busy}
          onChange={setTyped}
        />
        <MainButton label={t(busy ? 'directory.searching' : 'duplicates.search')} busy={busy} />
      </form>
      <p aria-live="polite">{news()}</p>
      <Problem text={found === 'failed' ? t('directory.failed') : undefined} />
      {typeof found === 'object' && <LookAlikes entries={found.entries} onChoose={onChoose} />}
    </section>
  );
}
