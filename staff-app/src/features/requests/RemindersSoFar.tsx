import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { longDateWithWeekday } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { groupPhone } from '../../shared/phone';
import { useMomentText } from '../../shared/useMomentText';

/** Then only the phone is left. */
const TO_PHONE: readonly string[] = ['RAN_OUT', 'TIME_OVER', 'NOT_POSSIBLE'];

/** How many reminders the Old Practice got since it was sent, and when the next one is due, or why none is. */
export function RemindersSoFar({ request }: { request: OpenedRequest }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const reminders = request.sent?.reminders;
  if (!reminders) {
    return null;
  }
  const { sent, most, lastAt, nextOn, why } = reminders;
  const day = nextOn && longDateWithWeekday(nextOn, i18n.language);
  const known = why && i18n.exists(`sending.reminders.why.${why}`) ? why : undefined;
  const text = known
    ? t(`sending.reminders.why.${known}`, { day, phone: groupPhone(request.oldPractice.phone) })
    : !why && day && t('sending.reminders.next', { day });
  return (
    <>
      <dl className="grid gap-2">
        <Detail label={t('sending.reminders.sent')}>
          {/* The practice can want fewer now than were sent. */}
          {most > 0 && sent <= most ? t('sending.reminders.ofMost', { sent, most }) : sent}
        </Detail>
        {lastAt && <Detail label={t('sending.reminders.last')}>{momentText(lastAt)}</Detail>}
      </dl>
      {text && (
        <p
          className={
            known && TO_PHONE.includes(known) ? 'rounded-xl bg-needbg px-4 py-3 text-need' : ''
          }
        >
          {text}
        </p>
      )}
    </>
  );
}
