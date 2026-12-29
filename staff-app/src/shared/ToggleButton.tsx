import { Button } from 'primereact/button';

interface ToggleButtonProps {
  label: string;
  isPressed: boolean;
  onPress: (isPressed: boolean) => void;
}

/** It stays pressed until it is pressed again. */
export function ToggleButton({ label, isPressed, onPress }: ToggleButtonProps) {
  return (
    <Button
      type="button"
      label={label}
      aria-pressed={isPressed}
      className={`min-h-11 cursor-pointer justify-self-start rounded-xl border-2 border-act px-4 py-2 font-semibold ${isPressed ? 'bg-act text-on' : 'text-act'}`}
      onClick={() => {
        onPress(!isPressed);
      }}
    />
  );
}
