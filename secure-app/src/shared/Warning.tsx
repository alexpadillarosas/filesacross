import { useId, useLayoutEffect, useRef } from 'react';
import { MainButton } from './Buttons';
import { Notice } from './Notice';

interface WarningProps {
  title: string;
  text: string;
  /** Why what was pressed didn't help. */
  problem: string | undefined;
  button: string;
  onPress: () => void;
}

/** Over everything else, so a screen reader reads it at once, and the keyboard is on its button. */
export function Warning({ title, text, problem, button, onPress }: WarningProps) {
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const shown = dialog.current;
    // Closing gives the focus back to where it was, but only while the dialog is still on the page.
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
        onPress();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-3xl border border-line bg-paper p-6 text-ink backdrop:bg-sea"
    >
      <div className="grid gap-5">
        <h2 id={id} className="text-2xl font-bold">
          {title}
        </h2>
        <p id={`${id}-text`}>{text}</p>
        <Notice text={problem} />
        <MainButton label={button} onClick={onPress} />
      </div>
    </dialog>
  );
}
