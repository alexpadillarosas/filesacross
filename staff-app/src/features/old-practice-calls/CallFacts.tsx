import { useTranslation } from 'react-i18next';
import type { OldPracticeCall } from '../../api/oldPracticeCalls';
import { useMomentText } from '../../shared/useMomentText';
import { resultOf } from './resultOf';

/** The call of the own practice, and what became of its address. */
export function CallFacts({ call }: { call: OldPracticeCall }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const { decidedBySuperAdmin, decidedBy } = call;
  const result = resultOf(call);
  const hasSecond = decidedBySuperAdmin || Boolean(decidedBy);
  return (
    <div className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <p>
        {t(`call.own.${result === 'CONFIRMED' && hasSecond ? 'CONFIRMED_BY_TWO' : result}`, {
          moment: momentText(call.calledAt),
          address: call.email,
          by: call.own ? t('call.you') : (call.calledBy ?? t('call.somebody')),
          second: decidedBySuperAdmin ? t('call.filesAcross') : (decidedBy ?? t('call.somebody')),
        })}
      </p>
      <p className="text-sm text-soft">{t('call.onlyYou')}</p>
    </div>
  );
}
