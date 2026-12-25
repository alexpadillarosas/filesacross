import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { EntryDetails } from './EntryDetails';

/** The one that was chosen, with its public details to compare. */
export function ChosenOldPractice({ entry }: { entry: OldPractice }) {
  const { t } = useTranslation();
  return (
    <>
      <p className="justify-self-start rounded-lg bg-needbg px-2 py-1 text-sm font-semibold text-need">
        {t(`directory.${entry.emailState}`)}
      </p>
      <p>{t('directory.notConfirmedHelp')}</p>
      <EntryDetails of={entry} />
    </>
  );
}
