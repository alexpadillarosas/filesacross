import { useTranslation } from 'react-i18next';
import type { EntryDecision, LookAlike, WaitingEntry } from '../../api/waitingEntries';
import { Detail } from '../../shared/Detail';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { EntryDetails } from '../../shared/EntryDetails';
import { FindLookAlike } from './FindLookAlike';
import { LookAlikes } from './LookAlikes';

interface WaitingEntryFactsProps {
  entry: WaitingEntry;
  similar: LookAlike[];
  more: boolean;
  onAsk: (decision: EntryDecision, staying?: LookAlike) => void;
  /** Others that a search showed. */
  onSeen: (others: LookAlike[]) => void;
  /** It waits no more. */
  onDecided: () => void;
  onSessionChanged: () => void;
}

/** The entry, why it waits, what looks like it, and the three answers. Nothing here is final. */
export function WaitingEntryFacts(props: WaitingEntryFactsProps) {
  const { entry, similar, more, onAsk, onSeen, onDecided, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const { oldPractice, practiceName, addedBy, addedAt, typedEmail, unusual, tooManyWords } = entry;
  const chooseSame = (one: LookAlike) => {
    onAsk('SAME', one);
  };
  return (
    <>
      <section className="grid gap-3">
        <h2 className="text-lg font-bold">{t('duplicates.new')}</h2>
        <EntryDetails of={oldPractice}>
          <Detail label={t('duplicates.practice')}>{practiceName}</Detail>
          {addedBy && <Detail label={t('duplicates.addedBy')}>{addedBy}</Detail>}
          <Detail label={t('duplicates.addedAt')}>{momentText(addedAt)}</Detail>
          {typedEmail && <Detail label={t('duplicates.typedEmail')}>{typedEmail}</Detail>}
        </EntryDetails>
        {unusual && <p>{t('duplicates.unusual')}</p>}
        {tooManyWords && <p>{t('duplicates.tooManyWords')}</p>}
      </section>
      <section className="grid gap-3">
        <h2 className="text-lg font-bold">{t('duplicates.similar')}</h2>
        {similar.length === 0 ? (
          <p>{t('duplicates.similarNone')}</p>
        ) : (
          <p>{t('duplicates.similarHelp')}</p>
        )}
        <LookAlikes entries={similar} onChoose={chooseSame} />
        {more && <p>{t('duplicates.similarMore', { count: similar.length })}</p>}
      </section>
      <FindLookAlike
        entry={oldPractice.id}
        onChoose={chooseSame}
        onSeen={onSeen}
        onDecided={onDecided}
        onSessionChanged={onSessionChanged}
      />
      <section className="grid gap-3">
        <h2 className="text-lg font-bold">{t('duplicates.otherwise')}</h2>
        {/* That is D-89, open: nobody can take away an entry that is in use. */}
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('duplicates.leaveIt')}</p>
        <TextButton
          label={t(similar.length === 0 ? 'duplicates.accept' : 'duplicates.different')}
          onClick={() => {
            onAsk('DIFFERENT');
          }}
        />
        <TextButton
          label={t('duplicates.reject')}
          onClick={() => {
            onAsk('REJECTED');
          }}
        />
      </section>
    </>
  );
}
