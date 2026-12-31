import { useTranslation } from 'react-i18next';
import type { LookAlike } from '../../api/waitingEntries';
import { Detail } from '../../shared/Detail';
import { EntryDetails } from '../../shared/EntryDetails';

/** Another entry, and which practices stand behind it. Only the Super Admin ever sees that. */
export function OtherEntry({ of }: { of: LookAlike }) {
  const { t } = useTranslation();
  const { oldPractice, addedBy, confirmedBy, onePractice, checkedByUs } = of;
  return (
    <>
      <EntryDetails of={oldPractice}>
        <Detail label={t('directory.confirmedEmail')}>
          {oldPractice.email ?? t('directory.noEmail')}
        </Detail>
        {addedBy && <Detail label={t('duplicates.practice')}>{addedBy}</Detail>}
        {confirmedBy && <Detail label={t('duplicates.confirmedBy')}>{confirmedBy}</Detail>}
      </EntryDetails>
      {checkedByUs ? (
        <p>{t('duplicates.checkedByUs')}</p>
      ) : (
        onePractice && (
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('duplicates.onePractice')}</p>
        )
      )}
    </>
  );
}
