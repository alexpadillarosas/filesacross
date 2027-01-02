import { useTranslation } from 'react-i18next';
import { ToggleButton } from './ToggleButton';
import { useNamesHidden } from './useNamesHidden';

/** For eyes in the waiting room. It stays pressed on this computer until it is pressed again. */
export function HideNames() {
  const { t } = useTranslation();
  const { areHidden, hide } = useNamesHidden();
  return <ToggleButton label={t('requests.hideNames')} isPressed={areHidden} onPress={hide} />;
}
