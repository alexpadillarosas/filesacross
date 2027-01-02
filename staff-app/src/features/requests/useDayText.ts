import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { dateOf, TimeZone } from '../../shared/times';
import { useMomentText } from '../../shared/useMomentText';

/**
 * The day on which some files came, or the moment when others came on the same day.
 *
 * @param all the moments of all that the page shows
 */
export function useDayText(all: readonly string[]) {
  const { i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const momentText = useMomentText();
  const dayOf = (moment: string) => dateOf(moment, i18n.language, timeZone);
  return (moment: string) =>
    all.filter((other) => dayOf(other) === dayOf(moment)).length > 1
      ? momentText(moment)
      : dayOf(moment);
}
