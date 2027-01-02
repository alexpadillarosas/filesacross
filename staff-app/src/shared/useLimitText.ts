import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { dateOf, roundedUp, timeOf, TimeZone } from './times';

/** Says when something that was done too often is possible again. */
export function useLimitText(
  text:
    | 'invite.limit'
    | 'reset.limit'
    | 'newPassword.limit'
    | 'directory.limit'
    | 'call.limit'
    | 'limits.limit'
    | 'request.limit'
    | 'requests.limit'
    | 'signing.limit'
    | 'emailForm.limit'
    | 'signedForm.limit'
    | 'patientCheck.limit'
    | 'sending.limit'
    | 'note.limit'
    | 'record.limit'
    | 'pause.limit'
    | 'needsYou.limit'
    | 'publicPage.limit'
    | 'paper.limit'
    | 'wrong.limit',
) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  return (limit: { nextAt: string }) => {
    const moment = roundedUp(limit.nextAt);
    return t(text, {
      time: timeOf(moment, i18n.language, timeZone),
      date: dateOf(moment, i18n.language, timeZone),
    });
  };
}
