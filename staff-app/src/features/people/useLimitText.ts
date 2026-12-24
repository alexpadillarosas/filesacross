import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import type { InvitationLimit } from '../../api/people';
import { dateOf, roundedUp, timeOf, TimeZone } from '../../shared/times';

/** Says when the practice can send its next invitation. */
export function useLimitText() {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  return (limit: InvitationLimit) => {
    const moment = roundedUp(limit.nextAt);
    return t('invite.limit', {
      time: timeOf(moment, i18n.language, timeZone),
      date: dateOf(moment, i18n.language, timeZone),
    });
  };
}
