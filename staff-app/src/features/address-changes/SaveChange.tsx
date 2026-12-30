import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { proposeChange, type ChangeRefusal, type CheckedChange } from '../../api/addressChanges';
import type { OldPracticeOverview, WrongCall } from '../../api/oldPracticeCalls';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { ListingLink } from '../../shared/ListingLink';
import { TwoAddresses } from './TwoAddresses';

interface SaveChangeProps {
  practice: string;
  overview: OldPracticeOverview;
  /** The same for all tries with this form. */
  form: string;
  typedBy: string;
  checked: CheckedChange;
  onProposed: (now: OldPracticeOverview) => void;
  onCorrect: () => void;
  /** Nothing was saved, because these must be corrected. */
  onWrong: (wrong: WrongCall[]) => void;
  /** An earlier try was saved with other details. */
  onUsed: () => void;
  /** The server knows another old address by now, and nobody has seen that one here. */
  onOutdated: () => void;
  onSessionChanged: () => void;
}

/** Both addresses, and what happens to the Requests of everybody as soon as this is proposed. */
export function SaveChange(props: SaveChangeProps) {
  const { practice, overview, form, typedBy, checked } = props;
  const { onProposed, onCorrect, onWrong, onUsed, onOutdated, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('call.limit');
  const [reason, setReason] = useState<ChangeRefusal | 'failed' | { nextAt: string }>();
  const [busy, setBusy] = useState(false);
  const { oldPractice, onlyFilesAcross } = overview;

  async function save() {
    setBusy(true);
    setReason(undefined);
    const result = await proposeChange(practice, oldPractice.id, { form, typedBy, checked }).catch(
      () => 'failed' as const,
    );
    if (typeof result === 'object' && 'oldPractice' in result) {
      onProposed(result);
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
    if (result === 'address-changed') {
      onOutdated();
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
      <p>{t(onlyFilesAcross ? 'change.reviewHelpFilesAcross' : 'change.reviewHelp')}</p>
      <dl className="grid gap-2">
        <Detail label={t('directory.field.name')}>{oldPractice.name}</Detail>
        <TwoAddresses oldEmail={checked.oldEmail} newEmail={checked.email} />
        <Detail label={t('call.phoneCalled')}>{groupPhone(oldPractice.phone)}</Detail>
        <Detail label={t('call.listingFound')}>
          <ListingLink address={checked.listing} text="call.openListing" />
        </Detail>
      </dl>
      <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('change.holdsAll')}</p>
      <p>{t('change.seenBy')}</p>
      <Problem
        takesFocus
        text={
          typeof reason === 'object' ? limitText(reason) : reason && t(`change.refused.${reason}`)
        }
      />
      <MainButton
        label={t(busy ? 'call.saving' : 'change.save')}
        busy={busy}
        onClick={() => void save()}
      />
      <TextButton label={t('call.correct')} busy={busy} onClick={onCorrect} />
    </>
  );
}
