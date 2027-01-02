import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { listPractices } from '../../api/practices';
import { searchForSupport, type SupportQuestion, type SupportRequest } from '../../api/support';
import { Choice } from '../../shared/Choice';
import { Detail } from '../../shared/Detail';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { RequestLink } from './RequestLink';
import { TimesNote } from './TimesNote';
import { useFound } from './useFound';
import { useSupportText } from './useSupportText';

/** What was typed and found. It stays while somebody looks at a Request and comes back. */
export interface SupportSearched {
  reference: string;
  practice: string;
  found?: { question: SupportQuestion; requests: SupportRequest[]; more: boolean } | undefined;
}

export const NOTHING_SEARCHED: SupportSearched = { reference: '', practice: '' };

interface SupportSearchProps {
  searched: SupportSearched;
  onSearched: (searched: SupportSearched) => void;
  onSessionChanged: () => void;
}

const byName = async (signal: AbortSignal) => {
  const practices = await listPractices(signal);
  return practices === 'session-changed' ? practices : { practices };
};

/** Requests of any practice, by their Reference or by the practice. */
export function SupportSearch({ searched, onSearched, onSessionChanged }: SupportSearchProps) {
  const { t } = useTranslation();
  const { reference, practice, found } = searched;
  const practices = useFound(byName, onSessionChanged);
  const [busy, setBusy] = useState<'find' | 'older'>();
  const [problem, setProblem] = useState<string>();
  const [hasFailed, setFailed] = useState(false);
  /** The first of those that were loaded last. */
  const [firstNew, setFirstNew] = useState<string>();
  const leaving = useRef<AbortController>(undefined);
  useEffect(
    () => () => {
      leaving.current?.abort();
    },
    [],
  );
  useEffect(() => {
    if (firstNew) {
      document.getElementById(firstNew)?.focus();
    }
  }, [firstNew]);

  async function ask(question: SupportQuestion, before: SupportRequest[]) {
    const closed = new AbortController();
    leaving.current = closed;
    setBusy(before.length > 0 ? 'older' : 'find');
    setFailed(false);
    const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
    const answer = await searchForSupport(question, signal).catch(() => 'problem' as const);
    if (closed.signal.aborted) {
      return;
    }
    setBusy(undefined);
    if (typeof answer === 'object') {
      const { requests, more } = answer;
      onSearched({
        reference,
        practice,
        found: { question, requests: [...before, ...requests], more },
      });
      setFirstNew(before.length > 0 ? requests[0]?.id : undefined);
      return;
    }
    setFailed(true);
    if (answer === 'session-changed') {
      onSessionChanged();
    }
  }

  function find() {
    const typed = reference.trim();
    if (!typed && !practice) {
      setProblem(t('support.nothingAsked'));
      return;
    }
    onSearched({ reference, practice });
    void ask(typed ? { reference: typed } : { practice }, []);
  }

  return (
    <>
      <form
        noValidate
        className="grid gap-4"
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) {
            find();
          }
        }}
      >
        <p className="text-sm text-soft">{t('support.searchHelp')}</p>
        <Field
          label={t('support.reference')}
          kind="recovery"
          autoComplete="off"
          value={reference}
          readOnly={busy !== undefined}
          problem={problem}
          onChange={(typed) => {
            setProblem(undefined);
            onSearched({ ...searched, reference: typed, practice: '' });
          }}
        />
        {practices.hasFailed ? (
          <div className="grid gap-1">
            <Problem text={t('support.practicesFailed')} />
            <TextButton label={t('support.again')} onClick={practices.again} />
          </div>
        ) : (
          <Choice
            label={t('support.practice')}
            none={t(practices.found ? 'support.noPractice' : 'support.loading')}
            value={practice}
            readOnly={busy !== undefined}
            options={(practices.found?.practices ?? []).map(({ id, name }) => ({
              value: id,
              label: name,
            }))}
            onChange={(chosen) => {
              setProblem(undefined);
              onSearched({ ...searched, practice: chosen, reference: '' });
            }}
          />
        )}
        <MainButton
          label={t(busy === 'find' ? 'support.finding' : 'support.find')}
          busy={busy !== undefined}
        />
      </form>
      <Problem text={hasFailed ? t('support.failed') : undefined} />
      <p role="status">{found && !busy && summary(found)}</p>
      {found && found.requests.length > 0 && <TimesNote />}
      {found && found.requests.length > 0 && (
        <ul className="grid gap-3">
          {found.requests.map((request) => (
            <li
              key={request.id}
              id={request.id}
              tabIndex={-1}
              className="grid gap-2 rounded-xl border border-line px-4 py-3 wrap-anywhere"
            >
              <RequestLink request={request.id} reference={request.reference} />
              <RequestFacts request={request} />
            </li>
          ))}
        </ul>
      )}
      {found?.more && (
        <TextButton
          label={t(busy === 'older' ? 'support.finding' : 'support.older')}
          busy={busy !== undefined}
          onClick={() => {
            const after = found.requests.at(-1);
            if (after && 'practice' in found.question) {
              void ask({ practice: found.question.practice, after }, found.requests);
            }
          }}
        />
      )}
    </>
  );

  function summary({ question, requests, more }: NonNullable<SupportSearched['found']>) {
    if (requests.length === 0) {
      return t('reference' in question ? 'support.none' : 'support.noneOfPractice');
    }
    return t(more ? 'support.foundMore' : 'support.found', { count: requests.length });
  }
}

/** Without anything about a Patient. */
export function RequestFacts({ request }: { request: SupportRequest }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const text = useSupportText();
  return (
    <dl className="grid gap-2">
      <Detail label={t('support.newPractice')}>{request.newPractice}</Detail>
      <Detail label={t('support.oldPractice')}>
        {request.oldPractice ?? t('support.notChosen')}
      </Detail>
      <Detail label={t('support.status')}>{text.status(request.status)}</Detail>
      <Detail label={t('support.since')}>{momentText(request.since)}</Detail>
      <Detail label={t('support.firstSent')}>
        {request.sentAt ? momentText(request.sentAt) : t('support.notSentYet')}
      </Detail>
    </dl>
  );
}
