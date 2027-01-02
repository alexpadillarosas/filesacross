import { useLayoutEffect, useId, useRef, type ReactNode } from 'react';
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
  /** Beside the list. Its words are in the list, so screen readers don't need it. */
  picture?: ReactNode;
  /** Why it wasn't accepted, under the list. */
  problem?: string | undefined;
  /** When it takes the place of what had the focus. */
  startsWithFocus?: boolean;
  /** While it is being sent. It keeps the focus. */
  readOnly?: boolean;
  /** Not for the later ones when several fields have a problem. */
  problemTakesFocus?: boolean;
}

/** One of a list. The browser's own, which every keyboard and screen reader knows. */
export function Choice<T extends string>(props: ChoiceProps<T>) {
  const { label, help, value, options, none, onChange, offer, picture, problem } = props;
  const { problemTakesFocus = true, startsWithFocus = false, readOnly = false } = props;
  const id = useId();
  const list = useRef<HTMLSelectElement>(null);
  useLayoutEffect(() => {
    if (problem && problemTakesFocus) {
      list.current?.focus();
    }
  }, [problem, problemTakesFocus]);
  useLayoutEffect(() => {
    if (startsWithFocus) {
      list.current?.focus();
    }
  }, [startsWithFocus]);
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
      <div className="flex items-center gap-3">
        <select
          ref={list}
          id={id}
          value={value}
          data-unsaved={value === '' ? undefined : ''}
          aria-describedby={
            [help && `${id}-help`, problem && `${id}-problem`].filter(Boolean).join(' ') ||
            undefined
          }
          aria-invalid={problem !== undefined}
          // A list has no "readonly". It goes back to its value by itself.
          aria-disabled={readOnly}
          onChange={(event) => {
            if (readOnly) {
              return;
            }
            onChange(options.find((one) => one.value === event.target.value)?.value ?? '');
          }}
          className="w-full min-w-0 rounded-xl border border-soft bg-paper px-4 py-3 text-ink"
        >
          <option value="">{none}</option>
          {options.map((one) => (
            <option key={one.value} value={one.value}>
              {one.label}
            </option>
          ))}
        </select>
        {picture}
      </div>
      {problem && (
        <p id={`${id}-problem`} className="rounded-xl bg-needbg px-4 py-3 text-need">
          {problem}
        </p>
      )}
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
