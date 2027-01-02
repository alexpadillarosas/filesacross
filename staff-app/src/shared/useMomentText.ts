import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { dateOf, timeOf, TimeZone } from './times';

/** The date and time of a moment, in the time zone of the practice. */
export function useMomentText() {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  return (moment: string) =>
    t('moment', {
      date: dateOf(moment, i18n.language, timeZone),
      time: timeOf(moment, i18n.language, timeZone),
    });
}
