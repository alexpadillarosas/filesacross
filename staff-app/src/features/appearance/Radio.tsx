import { useId, type ReactNode } from 'react';

interface RadioProps {
  /** The same for all of which only one can be chosen. */
  group: string;
  label: string;
  help?: string | undefined;
  picture?: ReactNode;
  checked: boolean;
  onChoose: () => void;
}

/** One of several. A press counts at once. */
export function Radio({ group, label, help, picture, checked, onChoose }: RadioProps) {
  const id = useId();
  return (
    <div className="grid grid-cols-[auto_1fr] items-center gap-x-3 gap-y-1">
      <input
        id={id}
        type="radio"
        name={group}
        checked={checked}
        aria-describedby={help && `${id}-help`}
        onChange={onChoose}
        className="size-6 accent-act"
      />
      <label htmlFor={id} className="flex items-center justify-between gap-3 font-semibold">
        {label}
        {picture}
      </label>
      {help && (
        <p id={`${id}-help`} className="col-start-2 text-sm text-soft">
          {help}
        </p>
      )}
    </div>
  );
}
