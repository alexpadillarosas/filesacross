import { Button } from 'primereact/button';

interface MainButtonProps {
  label: string;
  /** Without it, the button sends its form. */
  onClick?: () => void;
  /** It stays reachable while something is being sent, so the keyboard keeps its place. */
  busy?: boolean;
}

export function MainButton({ label, onClick, busy = false }: MainButtonProps) {
  return (
    <Button
      type={onClick ? 'button' : 'submit'}
      label={label}
      aria-disabled={busy}
      onClick={busy ? undefined : onClick}
      className="w-full cursor-pointer rounded-xl bg-act px-4 py-3 font-bold text-on hover:bg-act2 aria-disabled:cursor-progress"
    />
  );
}
