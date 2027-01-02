import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { useRefusedText } from './useRefusedText';

type LeftOut = NonNullable<OpenedRequest['received']>['leftOut'];

/** What is missing of what came at one time, and why. Never which. */
export function Incomplete({ leftOut }: { leftOut: LeftOut }) {
  const { t } = useTranslation();
  const refusedText = useRefusedText();
  return (
    leftOut.length > 0 && (
      <p className="rounded-xl bg-needbg px-4 py-3 text-need">
        {t('files.incomplete', {
          count: leftOut.reduce((sum, { count }) => sum + count, 0),
          reasons: refusedText(leftOut),
        })}
      </p>
    )
  );
}
