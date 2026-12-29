import { Button } from 'primereact/button';

interface MainButtonProps {
  label: string;
  /** Without it, the button sends its form. */
  onClick?: () => void;
  /** It stays reachable while something is being sent, so the keyboard keeps its place. */
  busy?: boolean;
  /** Nothing happens. What the page says beside it, with this ID, is why. */
  offBecause?: string;
}

export function MainButton({ label, onClick, busy = false, offBecause }: MainButtonProps) {
  const isOff = busy || offBecause !== undefined;
  return (
    <Button
      type={onClick ? 'button' : 'submit'}
      label={label}
      aria-disabled={isOff}
      aria-describedby={offBecause}
      onClick={isOff ? undefined : onClick}
      className="w-full cursor-pointer rounded-xl bg-act px-4 py-3 font-bold text-on hover:bg-act2 aria-disabled:cursor-progress"
    />
  );
}
