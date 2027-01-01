import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { groupPhone } from '../../shared/phone';
import { useMomentText } from '../../shared/useMomentText';
import { useRefusedText } from './useRefusedText';

type Told = NonNullable<OpenedRequest['notAccepted']>['told'];

/**
 * What the practice must know of files that it hasn't got: that they are checked, that none was
 * accepted, or that they were deleted. Never a name of one, because nobody has said yet that they are for this practice.
 */
export function FilesPart({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const refusedText = useRefusedText();
  const { checked, notAccepted, deleted, oldPractice } = request;
  if (!checked && !notAccepted && !deleted) {
    return null;
  }
  const toldText = (told: Told) =>
    t(`files.told.${told}`, { phone: groupPhone(oldPractice.phone) });
  return (
    <section className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('files.title')}</h2>
      {checked && (
        <>
          <p>{t('files.checked', { moment: momentText(checked.sentAt) })}</p>
          {checked.questions > 0 && (
            <p>
              {t('files.question', { count: checked.questions })}{' '}
              {checked.told && toldText(checked.told)}
            </p>
          )}
        </>
      )}
      {notAccepted && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t('files.notAccepted', {
            count: notAccepted.reasons.reduce((sum, { count }) => sum + count, 0),
            reasons: refusedText(notAccepted.reasons),
          })}{' '}
          {toldText(notAccepted.told)}
        </p>
      )}
      {deleted && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(`files.deleted.${deleted.why === 'NO_ANSWER' ? 'NO_ANSWER' : 'NOT_CHECKED'}`)}{' '}
          {toldText(deleted.told)}
        </p>
      )}
    </section>
  );
}
