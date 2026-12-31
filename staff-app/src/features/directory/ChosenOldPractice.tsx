import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { Detail } from '../../shared/Detail';
import { EntryDetails } from '../../shared/EntryDetails';

const LOOKS = {
  CONFIRMED: 'bg-okbg text-ok',
  NOT_CONFIRMED: 'bg-needbg text-need',
};

/** The one that was chosen, with its public details to compare. */
export function ChosenOldPractice({ entry }: { entry: OldPractice }) {
  const { t } = useTranslation();
  const { emailState, email } = entry;
  return (
    <>
      <p
        className={`justify-self-start rounded-lg px-2 py-1 text-sm font-semibold ${LOOKS[emailState]}`}
      >
        {t(`directory.${emailState}`)}
      </p>
      <p>
        {t(emailState === 'CONFIRMED' ? 'directory.confirmedHelp' : 'directory.notConfirmedHelp')}
      </p>
      <EntryDetails of={entry}>
        {email && <Detail label={t('directory.confirmedEmail')}>{email}</Detail>}
      </EntryDetails>
    </>
  );
}
