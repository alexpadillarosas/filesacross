import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  decideWaitingEntry,
  type EntryDecision,
  type LookAlike,
  type WaitingEntry,
} from '../../api/waitingEntries';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { EntryDetails } from '../../shared/EntryDetails';
import { OtherEntry } from './OtherEntry';

/** After these, what the page showed isn't so any more. */
export type Outdated = 'entry-decided' | 'entry-waits' | 'entry-gone' | 'entry-in-use';

interface DecideEntryProps {
  /** Of the Super Admin. */
  email: string;
  entry: WaitingEntry;
  /** The entry that stays, only when both are the same. */
  staying: LookAlike | undefined;
  decision: EntryDecision;
  /** Those that look like it. */
  similar: LookAlike[];
  /** The IDs of all that the pages showed beside it. */
  shown: string[];
  onDone: () => void;
  /** Others look like it now. */
  onSimilar: (similar: LookAlike[], more: boolean) => void;
  onOutdated: (why: Outdated) => void;
  onBack: () => void;
  onSessionChanged: () => void;
}

/** Whoever sees no other entry isn't asked whether both are different. */
export const wordOf = (decision: EntryDecision, similar: LookAlike[]) =>
  decision === 'DIFFERENT' && similar.length === 0 ? 'ACCEPT' : decision;

/** What the decision does, before it is made. Nobody can take it back. */
export function DecideEntry(props: DecideEntryProps) {
  const { email, entry, staying, decision, similar, shown, onDone } = props;
  const { onSimilar, onOutdated, onBack, onSessionChanged } = props;
  const { t } = useTranslation();
  /** That is D-88, open. The server asks for it too. */
  const [isOnePlace, setOnePlace] = useState(false);
  const [asksForTick, setAsksForTick] = useState(false);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<'failed' | 'temporarily-unavailable'>();
  const { oldPractice } = entry;
  const other = staying?.oldPractice;

  async function decide() {
    if (other && !isOnePlace) {
      setAsksForTick(true);
      return;
    }
    setBusy(true);
    setProblem(undefined);
    const answer = await decideWaitingEntry(oldPractice.id, email, {
      decision,
      shown,
      ...(other && { staying: other.id }),
    }).catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    switch (answer.result) {
      case 'done':
        onDone();
        break;
      case 'entry-similar':
        onSimilar(answer.similar, answer.more);
        break;
      case 'failed':
      case 'temporarily-unavailable':
        setProblem(answer.result);
        break;
      case 'not-found':
      case 'session-changed':
        // An entry never goes, so somebody else signed in meanwhile.
        setProblem('failed');
        onSessionChanged();
        break;
      default:
        onOutdated(answer.result);
    }
  }

  return (
    <>
      <div className="grid gap-5 sm:grid-cols-2">
        <section className="grid content-start gap-3">
          <h2 className="text-lg font-bold">{t('duplicates.new')}</h2>
          <EntryDetails of={oldPractice} />
        </section>
        {staying && (
          <section className="grid content-start gap-3">
            <h2 className="text-lg font-bold">{t('duplicates.stays')}</h2>
            <OtherEntry of={staying} />
          </section>
        )}
        {decision === 'DIFFERENT' && similar.length > 0 && (
          <section className="grid content-start gap-3">
            <h2 className="text-lg font-bold">{t('duplicates.similar')}</h2>
            <ul className="list-disc pl-5 wrap-anywhere">
              {similar.map(({ oldPractice: one }) => (
                <li key={one.id}>{t('directory.place', one)}</li>
              ))}
            </ul>
          </section>
        )}
      </div>
      <p>{t(`duplicates.effect.${decision}`, { name: other?.name })}</p>
      <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('duplicates.final')}</p>
      {other && (
        <Tick
          label={t('duplicates.onePlace')}
          help={t('duplicates.onePlaceHelp')}
          checked={isOnePlace}
          readOnly={busy}
          problem={asksForTick && !isOnePlace ? t('duplicates.onePlaceMissing') : undefined}
          onChange={setOnePlace}
        />
      )}
      <Problem takesFocus text={problem && t(`duplicates.refused.${problem}`)} />
      <MainButton
        label={t(busy ? 'duplicates.busy' : `duplicates.confirm.${wordOf(decision, similar)}`)}
        busy={busy}
        onClick={() => void decide()}
      />
      <TextButton label={t('duplicates.back')} busy={busy} onClick={onBack} />
    </>
  );
}
