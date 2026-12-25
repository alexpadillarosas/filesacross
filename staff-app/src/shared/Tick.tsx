import { Checkbox } from 'primereact/checkbox';
import { useLayoutEffect, useId, useRef } from 'react';

interface TickProps {
  label: string;
  help?: string;
  checked: boolean;
  onChange: (checked: boolean) => void;
  wrong?: boolean;
  /** Why it must be ticked, under the box. */
  problem?: string | undefined;
  /** Not for the later ones when several fields have a problem. */
  problemTakesFocus?: boolean;
  /** While it is being sent. It keeps the focus. */
  readOnly?: boolean;
}

/** One box to tick, with its label. */
export function Tick(props: TickProps) {
  const {
    label,
    help,
    checked,
    onChange,
    wrong = false,
    problem,
    problemTakesFocus = true,
    readOnly = false,
  } = props;
  const id = useId();
  const place = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (problem && problemTakesFocus) {
      place.current?.querySelector('input')?.focus();
    }
  }, [problem, problemTakesFocus]);
  return (
    <div ref={place} className="grid grid-cols-[auto_1fr] items-start gap-x-3 gap-y-1">
      <Checkbox
        inputId={id}
        checked={checked}
        aria-disabled={readOnly}
        invalid={wrong || problem !== undefined}
        aria-describedby={
          [help && `${id}-help`, problem && `${id}-problem`].filter(Boolean).join(' ') || undefined
        }
        onChange={(event) => {
          if (!readOnly) {
            onChange(event.checked ?? false);
          }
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
      {problem && (
        <p id={`${id}-problem`} className="col-start-2 rounded-xl bg-needbg px-4 py-3 text-need">
          {problem}
        </p>
      )}
    </div>
  );
}
