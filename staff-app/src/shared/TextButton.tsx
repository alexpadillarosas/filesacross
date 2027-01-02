import { Button } from 'primereact/button';
import { useId, useLayoutEffect } from 'react';

interface TextButtonProps {
  label: string;
  /** What a screen reader says in its place, beginning with the same words. */
  spoken?: string;
  onClick: () => void;
  busy?: boolean;
  /** When it takes the place of what had the focus. */
  startsWithFocus?: boolean;
  /** The ID of what tells it from others with nearly the same words. */
  describedBy?: string;
}

/** For what is less important than the main button. */
export function TextButton(props: TextButtonProps) {
  const { label, spoken, onClick, busy = false, startsWithFocus = false, describedBy } = props;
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
      aria-label={spoken ?? label}
      className="cursor-pointer justify-self-start rounded py-1 text-left text-act underline aria-disabled:cursor-progress"
      aria-disabled={busy}
      aria-describedby={describedBy}
      onClick={busy ? undefined : onClick}
    />
  );
}
