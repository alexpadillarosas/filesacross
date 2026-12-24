import { Checkbox } from 'primereact/checkbox';
import { useId } from 'react';

interface TickProps {
  label: string;
  help?: string;
  checked: boolean;
  onChange: (checked: boolean) => void;
  wrong?: boolean;
}

/** One box to tick, with its label. */
export function Tick({ label, help, checked, onChange, wrong = false }: TickProps) {
  const id = useId();
  return (
    <div className="grid grid-cols-[auto_1fr] items-start gap-x-3 gap-y-1">
      <Checkbox
        inputId={id}
        checked={checked}
        invalid={wrong}
        aria-describedby={help && `${id}-help`}
        onChange={(event) => {
          onChange(event.checked ?? false);
        }}
        // The browser's own box, without the second one that PrimeReact draws over it.
        pt={{ input: { className: 'mt-0.5 size-6 accent-act' }, box: { className: 'hidden' } }}
      />
      <label htmlFor={id} className="font-semibold">
        {label}
      </label>
      {help && (
        <p id={`${id}-help`} className="col-start-2 text-sm text-soft">
          {help}
        </p>
      )}
    </div>
  );
}
