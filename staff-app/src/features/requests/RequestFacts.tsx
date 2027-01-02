import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { groupPhone } from '../../shared/phone';
import { useDateText } from '../../shared/useDateText';
import { usePlaceText } from '../../shared/usePlaceText';
import { useStatusText } from './useStatusText';

/** Everything about one Request except what happened to it. */
export function RequestFacts(props: { request: OpenedRequest; isShort?: boolean }) {
  /** Then only what says nothing about the Patient. */
  const { request, isShort = false } = props;
  const { t, i18n } = useTranslation();
  const dateText = useDateText();
  const statusText = useStatusText();
  const { oldPractice, previousName, email, phone, appointment, status } = request;
  const { closedChoice, closedNote } = request;
  const choice = `stop.choice.${closedChoice ?? ''}`;
  const why = closedNote ?? (i18n.exists(choice) && t(choice as 'stop.choice.OTHER'));
  const placeText = usePlaceText();
  const isFinished = status === 'COMPLETE' || status === 'CLOSED';
  return (
    <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 @max-lg/panel:grid-cols-1">
      {!isShort && (
        <>
          <Detail label={t('request.patient')}>{request.patient}</Detail>
          <Detail label={t('request.field.dateOfBirth')}>
            {longDate(request.dateOfBirth, i18n.language)}
          </Detail>
          {previousName && <Detail label={t('request.previousName')}>{previousName}</Detail>}
          {email && <Detail label={t('request.field.email')}>{email}</Detail>}
          {phone && <Detail label={t('request.field.phone')}>{groupPhone(phone)}</Detail>}
          <Detail label={t('request.field.someoneElseSigns')}>
            {t(request.someoneElseSigns ? 'request.yes' : 'request.no')}
          </Detail>
        </>
      )}
      <Detail label={t('directory.entryTitle')}>
        {placeText(oldPractice)}
        {!oldPractice.state && (
          <span className="block font-normal">{t('directory.asWritten')}</span>
        )}
        {isFinished && oldPractice.rejected && (
          <span className="block font-normal">{t('requests.entryRejected')}</span>
        )}
      </Detail>
      {request.namedAs && (
        <Detail label={t('requests.namedAs')}>{t('directory.place', request.namedAs)}</Detail>
      )}
      {oldPractice.phone && (
        <Detail label={t('requests.oldPracticePhone')}>{groupPhone(oldPractice.phone)}</Detail>
      )}
      <Detail label={t('requests.reference')}>{request.reference}</Detail>
      <Detail label={t('requests.status')}>{statusText(request)}</Detail>
      {isFinished ? (
        <Detail label={t('requests.ended')}>{dateText(request.since)}</Detail>
      ) : (
        <Detail label={t('requests.waiting')}>{t('requests.days', { count: request.days })}</Detail>
      )}
      {!isShort && why && <Detail label={t('requests.closedReason')}>{why}</Detail>}
      {!isShort && appointment && (
        <Detail label={t('requests.appointment')}>{longDate(appointment, i18n.language)}</Detail>
      )}
    </dl>
  );
}
