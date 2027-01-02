import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { findWaitingCalls, type WaitingCalls as Found } from '../../api/oldPracticeCalls';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

interface WaitingCallsProps {
  practice: string;
  onChoose: (entry: OldPractice) => void;
  onSessionChanged: () => void;
}

/** Where the own practice needs a second person. Nothing is there when nothing waits. */
export function WaitingCalls({ practice, onChoose, onSessionChanged }: WaitingCallsProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [found, setFound] = useState<Found>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  const [busy, setBusy] = useState(false);
  const [moreFailed, setMoreFailed] = useState(false);
  const closing = useRef<AbortController>(undefined);

  useEffect(() => {
    const closed = new AbortController();
    closing.current = closed;
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findWaitingCalls(practice, undefined, signal).catch(
        () => 'failed' as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'failed') {
        setFailed(true);
      } else if (typeof answer === 'object') {
        setFound(answer);
      }
      // Otherwise the practice can't use the list at all, and the search says so.
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  async function more(shown: Found) {
    const closed = closing.current;
    if (!closed) {
      return;
    }
    setBusy(true);
    setMoreFailed(false);
    const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
    const last = shown.calls.at(-1)?.id;
    const answer = await findWaitingCalls(practice, last, signal).catch(() => 'failed' as const);
    if (closed.signal.aborted) {
      return;
    }
    setBusy(false);
    if (typeof answer === 'object') {
      setFound({ ...answer, calls: [...shown.calls, ...answer.calls] });
      return;
    }
    setMoreFailed(true);
    if (answer === 'session-changed') {
      onSessionChanged();
    }
  }

  if (failed) {
    return (
      <>
        <Problem text={t('call.waitingFailed')} />
        <TextButton
          label={t('call.again')}
          onClick={() => {
            setFailed(false);
            setTries(tries + 1);
          }}
        />
      </>
    );
  }
  if (!found || found.calls.length === 0) {
    return null;
  }
  const { onlyFilesAcross } = found;
  return (
    <section className="grid gap-3">
      <h2 className="font-bold">
        {t(onlyFilesAcross ? 'call.waitingForFilesAcross' : 'call.waiting')}
      </h2>
      <p>{t(onlyFilesAcross ? 'call.waitingForFilesAcrossHelp' : 'call.waitingHelp')}</p>
      <ul className="grid gap-3">
        {found.calls.map(({ id, oldPractice, calledBy, calledAt, own, possibleDuplicate }) => (
          <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere">
            <TextButton
              label={t('directory.place', {
                name: oldPractice.name,
                suburb: oldPractice.suburb,
                state: oldPractice.state,
              })}
              onClick={() => {
                onChoose(oldPractice);
              }}
            />
            <p className="text-sm text-soft">
              {own
                ? t(onlyFilesAcross ? 'call.waitingYoursForFilesAcross' : 'call.waitingYours')
                : t('call.waitingFrom', {
                    by: calledBy ?? t('call.somebody'),
                    moment: momentText(calledAt),
                  })}
            </p>
            {possibleDuplicate && <p className="text-sm text-soft">{t('call.waitingDuplicate')}</p>}
          </li>
        ))}
      </ul>
      <Problem text={moreFailed ? t('call.waitingFailed') : undefined} />
      {found.more && (
        <TextButton
          label={t(busy ? 'call.practices.loading' : 'call.waitingMore')}
          busy={busy}
          onClick={() => void more(found)}
        />
      )}
    </section>
  );
}
