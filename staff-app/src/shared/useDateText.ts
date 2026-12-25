import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { dateOf, TimeZone } from './times';

/** The date of a moment, in the time zone of the practice. */
export function useDateText() {
  const { i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  return (moment: string) => dateOf(moment, i18n.language, timeZone);
}
