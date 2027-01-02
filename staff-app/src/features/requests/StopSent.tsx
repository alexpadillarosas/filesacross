import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { RequestStop } from '../../api/requestStops';
import type { OpenedRequest } from '../../api/requests';
import { groupPhone } from '../../shared/phone';
import { useStatusText } from './useStatusText';

/** The Old Practice can have it, or had it. */
export function wasSent({ status }: OpenedRequest): boolean {
  switch (status) {
    case 'SENT':
    case 'OPENED':
    case 'CANNOT_UPLOAD':
    case 'REFUSED':
    case 'BEING_CHECKED':
    case 'NOT_COLLECTED':
      return true;
    default:
      return false;
  }
}

interface EffectsAfterSendingProps {
  request: OpenedRequest;
  telling: RequestStop['telling'];
}

/** What ends at once, what nobody can call back, and who tells the Old Practice. */
export function EffectsAfterSending({ request, telling }: EffectsAfterSendingProps) {
  const { t } = useTranslation();
  const { name, phone } = request.oldPractice;
  // At Ready to send, it was opened again, and the link ended before that.
  const hasStopped = request.status === 'REFUSED' || request.status === 'READY_TO_SEND';
  return (
    <>
      <p>{t(hasStopped ? 'stop.linkStopped' : 'stop.linkStops', { name })}</p>
      {request.status === 'BEING_CHECKED' ? (
        <p>{t('stop.notBackChecked', { name })}</p>
      ) : (
        telling !== 'NOBODY' && <p>{t('stop.notBack', { name })}</p>
      )}
      <p>{t(`stop.telling.${telling}`, { name, phone: groupPhone(phone) })}</p>
    </>
  );
}

/** What its end deleted, and whether the Old Practice has heard of it. If not, somebody must phone. */
export function EndOfSent({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { told, filesDeleted, oldPractice } = request;
  const mustPhone = told === 'NOT_TOLD' || told === 'UNSURE';
  return (
    <>
      {filesDeleted && <p>{t('stop.filesDeleted')}</p>}
      {told && (
        <p className={mustPhone ? 'font-semibold' : undefined}>
          {t(`stop.told.${told}`, { name: oldPractice.name, phone: groupPhone(oldPractice.phone) })}
        </p>
      )}
    </>
  );
}

/** Of the same signature. None of them ends with this one, so each has its own way to its end. */
export function SentOthers({ others }: { others: OpenedRequest['sentOthers'] }) {
  const { t } = useTranslation();
  const statusText = useStatusText();
  return (
    others.length > 0 && (
      <div className="grid gap-1">
        <p>{t('stop.sentOthers')}</p>
        <ul className="grid gap-1">
          {others.map(({ id, reference, oldPractice, status }) => (
            <li key={id} className="wrap-anywhere">
              <Link
                to={`/requests/${id}`}
                target="_blank"
                rel="noopener"
                className="rounded text-act underline"
              >
                {t('stop.sentOther', {
                  reference,
                  name: oldPractice,
                  status: statusText({ status }),
                })}
              </Link>
            </li>
          ))}
        </ul>
      </div>
    )
  );
}
