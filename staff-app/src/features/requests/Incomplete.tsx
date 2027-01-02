import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { useRefusedText } from './useRefusedText';

type LeftOut = NonNullable<OpenedRequest['received']>['leftOut'];

interface IncompleteProps {
  leftOut: LeftOut;
  /** Whether something came later of which nothing was left out. Nobody knows whether it was this. */
  isOlder?: boolean;
}

/** What is missing of what came at one time, and why. Never which. */
export function Incomplete({ leftOut, isOlder = false }: IncompleteProps) {
  const { t } = useTranslation();
  const refusedText = useRefusedText();
  const count = leftOut.reduce((sum, one) => sum + one.count, 0);
  if (isOlder && count > 0) {
    return <p>{t('files.leftOutBefore', { count })}</p>;
  }
  return (
    leftOut.length > 0 && (
      <p className="rounded-xl bg-needbg px-4 py-3 text-need">
        {t('files.incomplete', { count, reasons: refusedText(leftOut) })}
      </p>
    )
  );
}
