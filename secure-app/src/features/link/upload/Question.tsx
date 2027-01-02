import { useId, useLayoutEffect, useRef, type ReactNode } from 'react';

interface QuestionProps {
  title: string;
  /** What it means, before somebody decides it. */
  text: string;
  /** What can be chosen. */
  children: ReactNode;
  onClose: () => void;
}

/** Something about files that can't be undone. */
export function Question({ title, text, children, onClose }: QuestionProps) {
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
        event.preventDefault();
        onClose();
      }}
      className="m-auto w-[calc(100%-2rem)] max-w-md rounded-3xl border border-line bg-paper p-6 text-ink backdrop:bg-sea"
    >
      <div className="grid gap-5">
        <h2 id={id} className="text-2xl font-bold">
          {title}
        </h2>
        <p id={`${id}-text`}>{text}</p>
        {children}
      </div>
    </dialog>
  );
}
