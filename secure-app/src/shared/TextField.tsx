import { useId } from 'react';
import { Notice } from './Notice';

interface TextFieldProps {
  label: string;
  help?: string;
  value: string;
  onChange: (value: string) => void;
  kind?: 'text' | 'tel' | 'email';
  /** While what stands in it is being sent. It keeps the focus. */
  readOnly: boolean;
  /** Why it wasn't accepted, under the field. */
  problem: string | undefined;
  /** What stands beside it for several fields together: the IDs of the hint and of the problem. */
  shared?: { ids: string; isWrong: boolean };
}

export function TextField(props: TextFieldProps) {
  const { label, help, value, onChange, kind = 'text', readOnly, problem, shared } = props;
  const id = useId();
  return (
    <div className="grid gap-2">
      <label htmlFor={id} className="font-semibold">
        {label}
      </label>
      {help && <p id={`${id}-help`}>{help}</p>}
      <input
        id={id}
        type="text"
        inputMode={kind}
        // Never what the last person typed.
        autoComplete="off"
        autoCapitalize={kind === 'text' ? undefined : 'none'}
        spellCheck={false}
        readOnly={readOnly}
        value={value}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        aria-describedby={[help && `${id}-help`, `${id}-problem`, shared?.ids]
          .filter(Boolean)
          .join(' ')}
        aria-invalid={problem !== undefined || shared?.isWrong === true}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
      />
      <Notice id={`${id}-problem`} text={problem} />
    </div>
  );
}
