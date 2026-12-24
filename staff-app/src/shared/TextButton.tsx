import { Button } from 'primereact/button';

interface TextButtonProps {
  label: string;
  onClick: () => void;
  busy?: boolean;
}

/** For what is less important than the main button. */
export function TextButton({ label, onClick, busy = false }: TextButtonProps) {
  return (
    <Button
      type="button"
      label={label}
      className="cursor-pointer justify-self-start rounded py-1 text-left text-act underline aria-disabled:cursor-progress"
      aria-disabled={busy}
      onClick={busy ? undefined : onClick}
    />
  );
}
