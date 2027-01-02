import { useId, useLayoutEffect, useRef } from 'react';
import { Notice } from './Notice';

interface TextAreaProps {
  label: string;
  help: string;
  value: string;
  onChange: (value: string) => void;
  /** While what stands in it is being sent. It keeps the focus. */
  readOnly: boolean;
  /** Why it wasn't accepted, under the field, which then takes the focus. */
  problem: string | undefined;
}

/** For some sentences. */
export function TextArea({ label, help, value, onChange, readOnly, problem }: TextAreaProps) {
  const id = useId();
  const field = useRef<HTMLTextAreaElement>(null);
  useLayoutEffect(() => {
    if (problem) {
      field.current?.focus();
    }
  }, [problem]);
  return (
    <div className="grid gap-2">
      <label htmlFor={id} className="font-semibold">
        {label}
      </label>
      <p id={`${id}-help`}>{help}</p>
      <textarea
        ref={field}
        id={id}
        rows={3}
        // Never what the last person typed.
        autoComplete="off"
        readOnly={readOnly}
        value={value}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        aria-describedby={`${id}-help ${id}-problem`}
        aria-invalid={problem !== undefined}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
      />
      <Notice id={`${id}-problem`} text={problem} />
    </div>
  );
}
