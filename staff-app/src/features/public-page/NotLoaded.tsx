import { useTranslation } from 'react-i18next';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

interface NotLoadedProps {
  /** Whether something older is still shown. */
  isOlderShown: boolean;
  onAgain: () => void;
}

/** The server didn't say how the public page is now. */
export function NotLoaded({ isOlderShown, onAgain }: NotLoadedProps) {
  const { t } = useTranslation();
  return (
    <>
      <Problem text={t(isOlderShown ? 'publicPage.notLoaded' : 'publicPage.loadFailed')} />
      <MainButton label={t('settings.again')} onClick={onAgain} />
    </>
  );
}
