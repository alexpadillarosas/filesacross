import { Button } from 'primereact/button';
import { useId, useLayoutEffect } from 'react';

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
  const id = useId();
  useLayoutEffect(() => {
    if (startsWithFocus) {
      // Found by its ID, because PrimeReact fills a "ref" only later.
      document.getElementById(id)?.focus();
    }
  }, [id, startsWithFocus]);
  return (
    <Button
      id={id}
      type="button"
      label={label}
      className="cursor-pointer justify-self-start rounded py-1 text-left text-act underline aria-disabled:cursor-progress"
      aria-disabled={busy}
      onClick={busy ? undefined : onClick}
    />
  );
}
