import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/Buttons';

/** @param onAgain when it didn't work, because nothing answered */
export function Opening({ onAgain }: { onAgain?: () => void }) {
  const { t } = useTranslation();
  return (
    <Page title={t('page.opening.title')} status={onAgain && t('status.problem')}>
      {onAgain ? (
        <MainButton label={t('page.opening.again')} onClick={onAgain} />
      ) : (
        <p>{t('page.opening.waiting')}</p>
      )}
    </Page>
  );
}
