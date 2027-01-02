import { useId, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ChoiceButton, MainButton, TextButton } from '../../shared/Buttons';
import type { Form } from './useForm';

interface ClearEverythingProps {
  form: Form;
}

/** For whoever leaves a computer that others use. Not while nobody knows whether it is signed. */
export function ClearButton({ form }: ClearEverythingProps) {
  const { t } = useTranslation();
  return (
    <TextButton
      label={t('form.clear.button')}
      busy={form.state.onTheirWay > 0}
      onClick={form.askToClear}
    />
  );
}

/** It asks once, and stays until somebody answers, whatever happens to the page behind it. */
export function ClearQuestion({ form }: ClearEverythingProps) {
  return form.state.isClearing && <Question onYes={form.clear} onNo={form.keep} />;
}

function Question({ onYes, onNo }: { onYes: () => void; onNo: () => void }) {
  const { t } = useTranslation();
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  // Closed while it is still on the page, because only then the focus goes back to where it was.
  useLayoutEffect(() => {
    const shown = dialog.current;
    shown?.showModal();
    return () => {
      shown?.close();
      // The button that opened it can be gone by now. Then the page begins at its title.
      if (document.activeElement === document.body) {
        document.querySelector('h1')?.focus();
      }
    };
  }, []);
  return (
    <dialog
      ref={dialog}
      aria-labelledby={id}
      aria-describedby={`${id}-text`}
      onCancel={(event) => {
        event.preventDefault();
        onNo();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-3xl border border-line bg-paper p-6 text-ink backdrop:bg-sea"
    >
      <div className="grid gap-5">
        <h2 id={id} className="text-2xl font-bold">
          {t('form.clear.title')}
        </h2>
        <p id={`${id}-text`}>{t('form.clear.text')}</p>
        <MainButton label={t('form.clear.yes')} onClick={onYes} />
        <ChoiceButton label={t('form.clear.no')} onClick={onNo} />
      </div>
    </dialog>
  );
}
