import { useId, useRef } from 'react';
import { TextButton } from './TextButton';

interface ChoiceProps<T extends string> {
  label: string;
  help?: string;
  /** Empty when nothing is chosen. */
  value: T | '';
  options: readonly { value: T; label: string }[];
  /** What the first line says, which chooses nothing. */
  none: string;
  onChange: (value: T | '') => void;
  /** Another choice that is more usual, and why. */
  offer?: { text: string; label: string; value: T } | undefined;
}

/** One of a list. The browser's own, which every keyboard and screen reader knows. */
export function Choice<T extends string>(props: ChoiceProps<T>) {
  const { label, help, value, options, none, onChange, offer } = props;
  const id = useId();
  const list = useRef<HTMLSelectElement>(null);
  return (
    <div className="grid gap-1">
      <label htmlFor={id} className="font-semibold">
        {label}
      </label>
      {help && (
        <p id={`${id}-help`} className="text-sm text-soft">
          {help}
        </p>
      )}
      <select
        ref={list}
        id={id}
        value={value}
        aria-describedby={help && `${id}-help`}
        onChange={(event) => {
          onChange(options.find((one) => one.value === event.target.value)?.value ?? '');
        }}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-ink"
      >
        <option value="">{none}</option>
        {options.map((one) => (
          <option key={one.value} value={one.value}>
            {one.label}
          </option>
        ))}
      </select>
      <div aria-live="polite">
        {offer && (
          <>
            <p className="text-sm">{offer.text}</p>
            <TextButton
              label={offer.label}
              onClick={() => {
                onChange(offer.value);
                list.current?.focus();
              }}
            />
          </>
        )}
      </div>
    </div>
  );
}
