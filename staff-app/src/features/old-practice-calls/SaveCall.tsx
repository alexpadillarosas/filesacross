import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  recordCall,
  type CallRefusal,
  type CheckedCall,
  type OldPracticeOverview,
  type WrongCall,
} from '../../api/oldPracticeCalls';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { ListingLink } from '../../shared/ListingLink';

interface SaveCallProps {
  practice: string;
  overview: OldPracticeOverview;
  /** The same for all tries with this form. */
  form: string;
  typedBy: string;
  checked: CheckedCall;
  onRecorded: (now: OldPracticeOverview) => void;
  onCorrect: () => void;
  /** Nothing was saved, because these must be corrected. */
  onWrong: (wrong: WrongCall[]) => void;
  /** An earlier try was saved with other details. */
  onUsed: () => void;
  onSessionChanged: () => void;
}

/** Exactly the address that will be confirmed, because nobody can take it back. */
export function SaveCall(props: SaveCallProps) {
  const { practice, overview, form, typedBy, checked } = props;
  const { onRecorded, onCorrect, onWrong, onUsed, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('call.limit');
  const [reason, setReason] = useState<CallRefusal | 'failed' | { nextAt: string }>();
  const [busy, setBusy] = useState(false);
  const { oldPractice, needsSecond, onlyFilesAcross } = overview;
  const waitsFor = onlyFilesAcross ? 'FilesAcross' : needsSecond ? 'Second' : '';

  async function save() {
    setBusy(true);
    setReason(undefined);
    const result = await recordCall(practice, oldPractice.id, { form, typedBy, checked }).catch(
      () => 'failed' as const,
    );
    if (typeof result === 'object' && 'oldPractice' in result) {
      onRecorded(result);
      return;
    }
    if (typeof result === 'object' && 'wrong' in result) {
      onWrong(result.wrong);
      return;
    }
    if (result === 'form-used') {
      onUsed();
      return;
    }
    setBusy(false);
    if (result === 'session-changed') {
      setReason('failed');
      onSessionChanged();
    } else {
      setReason(result);
    }
  }

  return (
    <>
      <p>{t(`call.reviewHelp${waitsFor}`)}</p>
      <dl className="grid gap-2">
        <Detail label={t('directory.field.name')}>{oldPractice.name}</Detail>
        <Detail label={t('call.phoneCalled')}>{groupPhone(oldPractice.phone)}</Detail>
        <Detail label={t('call.listingFound')}>
          <ListingLink address={checked.listing} text="call.openListing" />
        </Detail>
        <Detail label={t('call.emailGiven')}>
          <span className="font-mono text-lg">{checked.email}</span>
        </Detail>
      </dl>
      <p>{t('call.seenBy')}</p>
      <Problem
        takesFocus
        text={
          typeof reason === 'object' ? limitText(reason) : reason && t(`call.refused.${reason}`)
        }
      />
      <MainButton
        label={t(
          busy
            ? 'call.saving'
            : waitsFor === 'FilesAcross'
              ? 'call.saveForFilesAcross'
              : waitsFor
                ? 'call.saveSecond'
                : 'call.save',
        )}
        busy={busy}
        onClick={() => void save()}
      />
      <TextButton label={t('call.correct')} busy={busy} onClick={onCorrect} />
    </>
  );
}
