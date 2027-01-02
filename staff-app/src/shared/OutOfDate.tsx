import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { Updates } from './updates';

/** Above what is asked for again and again. Its place is always there, so it is read aloud. */
export function OutOfDate({ isShown }: { isShown: boolean }) {
  const { t } = useTranslation();
  const { isPaused } = useContext(Updates);
  return (
    <p
      aria-live="polite"
      className={isShown ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
    >
      {isShown && t(isPaused ? 'requests.oldPaused' : 'requests.old')}
    </p>
  );
}
