import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { TimeZone } from '../../shared/times';
import { isUnder18 } from './under18';

interface Under18ReminderProps {
  /** Such as 1961-04-23. Perhaps it isn't typed to its end yet. */
  dateOfBirth: string;
  someoneElseSigns: boolean;
}

/** Only a reminder: FilesAcross never decides who can sign. */
export function Under18Reminder({ dateOfBirth, someoneElseSigns }: Under18ReminderProps) {
  const { t } = useTranslation();
  const timeZone = useContext(TimeZone);
  const isShown = !someoneElseSigns && isUnder18(dateOfBirth, timeZone);
  return (
    <p
      aria-live="polite"
      className={isShown ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
    >
      {isShown && t('request.under18')}
    </p>
  );
}
