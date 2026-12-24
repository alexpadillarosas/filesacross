import { Button } from 'primereact/button';
import { useLayoutEffect, useRef } from 'react';

interface TextButtonProps {
  label: string;
  onClick: () => void;
  busy?: boolean;
  /** When it takes the place of what had the focus. */
  startsWithFocus?: boolean;
}

/** For what is less important than the main button. */
export function TextButton(props: TextButtonProps) {
  const { label, onClick, busy = false, startsWithFocus = false } = props;
  const button = useRef<Button>(null);
  useLayoutEffect(() => {
    if (startsWithFocus) {
      // Its types name the component, but it hands out the element.
      (button.current as unknown as HTMLButtonElement | null)?.focus();
    }
  }, [startsWithFocus]);
  return (
    <Button
      ref={button}
      type="button"
      label={label}
      className="cursor-pointer justify-self-start rounded py-1 text-left text-act underline aria-disabled:cursor-progress"
      aria-disabled={busy}
      onClick={busy ? undefined : onClick}
    />
  );
}
