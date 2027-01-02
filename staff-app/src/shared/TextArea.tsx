import { useId, useLayoutEffect, useRef, useState } from 'react';

interface TextAreaProps {
  label: string;
  help: string;
  value: string;
  onChange: (value: string) => void;
  /** Why it wasn't accepted. It stands under the field, which then takes the focus. */
  problem: string | undefined;
  /** Not for a later one when several fields have a problem. */
  problemTakesFocus?: boolean;
  /** How many lines are seen at once. */
  rows?: number;
  /** For a field that takes the place of what had the focus. */
  startsWithFocus: boolean;
  /** While what stands in it is being sent. It keeps the focus. */
  readOnly: boolean;
  /** Each line has the direction of its language. */
  dir?: 'auto';
  /** What isn't lost when the field goes. Without it, that is nothing. */
  kept?: string;
  /** Says that the text is hidden while nobody is in the field. Without it, the text is always seen. */
  hidden?: string | undefined;
}

/** For a few sentences, or a whole text. */
export function TextArea(props: TextAreaProps) {
  const { label, help, value, onChange, problem, startsWithFocus, readOnly } = props;
  const { rows = 3, problemTakesFocus = true, dir, kept = '', hidden } = props;
  const id = useId();
  const field = useRef<HTMLTextAreaElement>(null);
  const [hasFocus, setFocus] = useState(false);
  const isHidden = hidden !== undefined && !hasFocus && value !== '';
  useLayoutEffect(() => {
    if ((problem && problemTakesFocus) || startsWithFocus) {
      field.current?.focus();
    }
  }, [problem, problemTakesFocus, startsWithFocus]);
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
        rows={rows}
        dir={dir}
        autoComplete="off"
        readOnly={readOnly}
        // Not only covered: whoever looks at the page or copies it finds nothing.
        value={isHidden ? '' : value}
        data-unsaved={value === kept ? undefined : ''}
        onFocus={() => {
          setFocus(true);
        }}
        onBlur={() => {
          setFocus(false);
        }}
        aria-describedby={problem ? `${id}-help ${id}-problem` : `${id}-help`}
        aria-invalid={problem !== undefined}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-ink"
      />
      {isHidden && <p className="text-sm">{hidden}</p>}
      {problem && (
        <p
          id={`${id}-problem`}
          className="rounded-xl bg-needbg px-4 py-3 whitespace-pre-line text-need"
        >
          {problem}
        </p>
      )}
    </div>
  );
}
