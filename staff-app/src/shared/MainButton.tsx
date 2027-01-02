import { Button } from 'primereact/button';
import { useId, useLayoutEffect } from 'react';

interface MainButtonProps {
  label: string;
  /** Without it, the button sends its form. */
  onClick?: () => void;
  /** It stays reachable while something is being sent, so the keyboard keeps its place. */
  busy?: boolean;
  /** Nothing happens. What the page says beside it, with this ID, is why. */
  offBecause?: string;
  /** When it takes the place of what had the focus. */
  startsWithFocus?: boolean;
}

export function MainButton(props: MainButtonProps) {
  const { label, onClick, busy = false, offBecause, startsWithFocus = false } = props;
  const isOff = busy || offBecause !== undefined;
  const id = useId();
  useLayoutEffect(() => {
    if (startsWithFocus) {
      // As in TextButton.
      document.getElementById(id)?.focus();
    }
  }, [id, startsWithFocus]);
  return (
    <Button
      id={id}
      type={onClick ? 'button' : 'submit'}
      label={label}
      aria-disabled={isOff}
      aria-describedby={offBecause}
      onClick={isOff ? undefined : onClick}
      className="w-full cursor-pointer rounded-xl bg-act px-4 py-3 font-bold text-on hover:bg-act2 aria-disabled:cursor-progress"
    />
  );
}
