import { useEffect, useId, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { MainButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';

interface WarningProps {
  minutes: number;
  /** Whether nothing can put the end off any more. */
  isLast: boolean;
  /** The server doesn't answer. */
  unreachable: boolean;
  onStay: () => void;
  onGoOn: () => void;
}

/** Over everything else, so a screen reader reads it at once, and the keyboard is on its button. */
export function Warning({ minutes, isLast, unreachable, onStay, onGoOn }: WarningProps) {
  const { t } = useTranslation();
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const press = isLast ? onGoOn : onStay;
  useEffect(() => {
    const shown = dialog.current;
    // Closing gives the focus back to where it was.
    shown?.showModal();
    return () => {
      shown?.close();
    };
  }, []);
  return (
    <dialog
      ref={dialog}
      aria-labelledby={id}
      aria-describedby={`${id}-text`}
      onCancel={(event) => {
        // The Escape key is a sign of somebody too.
        event.preventDefault();
        press();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-3xl border border-line bg-paper p-6 text-ink backdrop:bg-sea"
    >
      <div className="grid gap-5">
        <h2 id={id} className="text-2xl font-bold">
          {t(isLast ? 'warning.lastTitle' : 'warning.title')}
        </h2>
        <p id={`${id}-text`}>{t(isLast ? 'warning.last' : 'warning.text', { count: minutes })}</p>
        <Notice text={unreachable && !isLast ? t('warning.notSent') : undefined} />
        <MainButton label={t(isLast ? 'warning.goOn' : 'warning.stay')} onClick={press} />
      </div>
    </dialog>
  );
}
