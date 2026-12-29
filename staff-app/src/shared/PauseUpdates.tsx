import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { TextButton } from './TextButton';
import { ToggleButton } from './ToggleButton';
import { Updates } from './updates';

/** What changes by itself can be stopped (WCAG 2.2.2), and then asked for. */
export function PauseUpdates() {
  const { t } = useTranslation();
  const { isPaused, pause, check, answers } = useContext(Updates);
  return (
    <>
      <ToggleButton label={t('requests.pause')} isPressed={isPaused} onPress={pause} />
      {isPaused && <TextButton label={t('requests.checkNow')} onClick={check} />}
      <p aria-live="polite" className="sr-only">
        {isPaused && answers > 0 && <span key={answers}>{t('requests.checked')}</span>}
      </p>
    </>
  );
}
