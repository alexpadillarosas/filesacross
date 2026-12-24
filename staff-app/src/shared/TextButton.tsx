import { Button } from 'primereact/button';

interface TextButtonProps {
  label: string;
  onClick: () => void;
}

/** For what is less important than the main button. */
export function TextButton({ label, onClick }: TextButtonProps) {
  return (
    <Button
      type="button"
      label={label}
      className="cursor-pointer justify-self-start rounded py-1 text-left text-act underline"
      onClick={onClick}
    />
  );
}
