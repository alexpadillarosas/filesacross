import { useId, useLayoutEffect, useRef } from 'react';

interface TextAreaProps {
  label: string;
  help: string;
  value: string;
  onChange: (value: string) => void;
  /** Why it wasn't accepted. It stands under the field, which then takes the focus. */
  problem: string | undefined;
  /** For a field that takes the place of what had the focus. */
  startsWithFocus: boolean;
  /** While what stands in it is being sent. It keeps the focus. */
  readOnly: boolean;
}

/** For a few sentences. */
export function TextArea(props: TextAreaProps) {
  const { label, help, value, onChange, problem, startsWithFocus, readOnly } = props;
  const id = useId();
  const field = useRef<HTMLTextAreaElement>(null);
  useLayoutEffect(() => {
    if (problem || startsWithFocus) {
      field.current?.focus();
    }
  }, [problem, startsWithFocus]);
  return (
    <div className="grid w-full gap-1">
      <label htmlFor={id} className="font-semibold">
        {label}
      </label>
      <p id={`${id}-help`} className="text-sm text-soft">
        {help}
      </p>
      <textarea
        ref={field}
        id={id}
        rows={3}
        autoComplete="off"
        readOnly={readOnly}
        value={value}
        aria-describedby={problem ? `${id}-help ${id}-problem` : `${id}-help`}
        aria-invalid={problem !== undefined}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-ink"
      />
      {problem && (
        <p id={`${id}-problem`} className="rounded-xl bg-needbg px-4 py-3 text-need">
          {problem}
        </p>
      )}
    </div>
  );
}
