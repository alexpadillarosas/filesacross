import { useTranslation } from 'react-i18next';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

/** In the place of what hasn't come yet. */
export function Loading({ hasFailed, onAgain }: { hasFailed: boolean; onAgain: () => void }) {
  const { t } = useTranslation();
  return (
    <>
      <p aria-live="polite">{!hasFailed && t('support.loading')}</p>
      <Problem text={hasFailed ? t('support.failed') : undefined} />
      {hasFailed && <MainButton label={t('support.again')} onClick={onAgain} />}
    </>
  );
}
