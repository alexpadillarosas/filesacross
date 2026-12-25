import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  searchOldPractices,
  type FoundOldPractices,
  type OldPractice,
  type Refusal,
} from '../../api/directory';
import { Field } from '../../shared/Field';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { EntryList } from './EntryList';

/** So that not every letter asks the server. */
const PAUSE = 300;

interface FindOldPracticeProps {
  practice: string;
  /** What was typed before. */
  start: string;
  onChoose: (entry: OldPractice, typed: string) => void;
  onAdd: (typed: string) => void;
  onSessionChanged: () => void;
}

interface Answer {
  /** What it is about. */
  typed: string;
  tries: number;
  found: FoundOldPractices | Refusal | 'failed';
}

/** Searches while somebody types. An answer to an earlier text never replaces a newer one. */
export function FindOldPractice(props: FindOldPracticeProps) {
  const { practice, start, onChoose, onAdd, onSessionChanged } = props;
  const { t } = useTranslation();
  const [typed, setTyped] = useState(start);
  const [tries, setTries] = useState(0);
  const [answer, setAnswer] = useState<Answer>();
  const isEmpty = typed.trim() === '';

  useEffect(() => {
    if (isEmpty) {
      return;
    }
    const closed = new AbortController();
    async function search() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const found = await searchOldPractices(practice, typed, signal).catch(
        () => 'failed' as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      if (found === 'session-changed') {
        onSessionChanged();
      } else {
        setAnswer({ typed, tries, found });
      }
    }
    const pause = setTimeout(() => void search(), PAUSE);
    return () => {
      clearTimeout(pause);
      closed.abort();
    };
  }, [practice, typed, isEmpty, tries, onSessionChanged]);

  const isSearching = !isEmpty && (answer?.typed !== typed || answer.tries !== tries);
  const said = isEmpty || isSearching ? undefined : answer?.found;
  // The earlier ones stay until the next answer, so that the page doesn't jump at each letter.
  const last = !isEmpty && typeof answer?.found === 'object' ? answer.found : undefined;
  const news = () => {
    if (isSearching) {
      return t('directory.searching');
    }
    if (typeof said !== 'object') {
      return undefined;
    }
    if (said.tooShort) {
      return t('directory.too-short');
    }
    if (said.tooLong) {
      return t('directory.too-long');
    }
    const count = said.entries.length;
    if (said.more) {
      return t('directory.more', { count });
    }
    return count === 0 ? t('directory.none') : t('directory.found', { count });
  };
  const problem = typeof said === 'string' ? t(`directory.${said}`) : undefined;
  return (
    <>
      <p>{t('directory.help')}</p>
      <form
        role="search"
        className="grid gap-5"
        onSubmit={(event) => {
          // It searches by itself, and what is typed must not go into the address.
          event.preventDefault();
        }}
      >
        <Field
          kind="text"
          label={t('directory.search')}
          help={t('directory.searchHelp')}
          autoComplete="off"
          value={typed}
          onChange={setTyped}
        />
      </form>
      <p aria-live="polite">{news()}</p>
      <Problem text={problem} />
      {said === 'failed' && (
        <TextButton
          label={t('directory.again')}
          onClick={() => {
            setTries(tries + 1);
          }}
        />
      )}
      {last && last.entries.length > 0 && (
        <EntryList
          entries={last.entries}
          text="place"
          onChoose={(entry) => {
            onChoose(entry, typed);
          }}
        />
      )}
      {typeof said === 'object' && !said.tooShort && !said.tooLong && (
        <TextButton
          label={t('directory.add')}
          onClick={() => {
            onAdd(typed);
          }}
        />
      )}
    </>
  );
}
