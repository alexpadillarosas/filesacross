import { useTranslation } from 'react-i18next';
import type { OldPracticeCall } from '../../api/oldPracticeCalls';
import { useMomentText } from '../../shared/useMomentText';
import { resultOf } from './resultOf';

interface CallFactsProps {
  call: OldPracticeCall;
  /** Whether nobody else can decide about it now. */
  onlyFilesAcross: boolean;
}

/** The call of the own practice, and what became of its address. */
export function CallFacts({ call, onlyFilesAcross }: CallFactsProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const { decidedBySuperAdmin, decidedBy } = call;
  const result = resultOf(call);
  const how = result === 'WAITING' && onlyFilesAcross ? 'WAITING_FOR_FILES_ACROSS' : result;
  const hasSecond = decidedBySuperAdmin || Boolean(decidedBy);
  return (
    <div className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <p>
        {t(`call.own.${how === 'CONFIRMED' && hasSecond ? 'CONFIRMED_BY_TWO' : how}`, {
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
