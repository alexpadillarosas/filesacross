import { Button } from 'primereact/button';
import { InputText } from 'primereact/inputtext';
import { useLayoutEffect, useId, useState, type HTMLInputAutoCompleteAttribute } from 'react';
import { useTranslation } from 'react-i18next';

interface FieldProps {
  label: string;
  help?: string;
  value: string;
  onChange: (value: string) => void;
  autoComplete: HTMLInputAutoCompleteAttribute;
  /** "code" is for the digits of an authenticator app, "recovery" for a recovery code. */
  kind?:
    'email' | 'password' | 'code' | 'recovery' | 'text' | 'number' | 'phone' | 'web' | 'colour';
  wrong?: boolean;
  /** Why it wasn't accepted. It stands under the field, which then takes the focus. */
  problem?: string | undefined;
  /** Not for the later ones when several fields have a problem. */
  problemTakesFocus?: boolean;
  /** For a field that takes the place of what had the focus. */
  startsWithFocus?: boolean;
  /** While what stands in it is being sent. It keeps the focus. */
  readOnly?: boolean;
}

const LOOKS = {
  email: '',
  password: '',
  code: 'text-center text-2xl tracking-widest',
  recovery: 'font-mono',
  text: '',
  number: '',
  phone: '',
  web: '',
  colour: 'font-mono',
};

const INPUT_MODES = {
  email: 'email',
  password: undefined,
  code: 'numeric',
  recovery: undefined,
  text: undefined,
  number: 'numeric',
  phone: 'tel',
  web: 'url',
  colour: undefined,
} as const;

/** A text field with its label. A password can be shown. */
export function Field(props: FieldProps) {
  const {
    label,
    help,
    value,
    onChange,
    autoComplete,
    kind = 'email',
    wrong = false,
    problem,
    problemTakesFocus = true,
    startsWithFocus = false,
    readOnly = false,
  } = props;
  const { t } = useTranslation();
  const id = useId();
  const [visible, setVisible] = useState(false);
  const isPassword = kind === 'password';
  useLayoutEffect(() => {
    if (problem && problemTakesFocus) {
      // Found by its ID, because PrimeReact fills a "ref" only later.
      document.getElementById(id)?.focus();
    }
  }, [id, problem, problemTakesFocus]);
  useLayoutEffect(() => {
    if (startsWithFocus) {
      document.getElementById(id)?.focus();
    }
  }, [id, startsWithFocus]);
  return (
    <div className="grid gap-1">
      <div className="flex items-baseline justify-between gap-4">
        <label htmlFor={id} className="font-semibold">
          {label}
        </label>
        {isPassword && (
          <Button
            type="button"
            label={t(visible ? 'password.hide' : 'password.show')}
            className="cursor-pointer rounded py-1 text-sm text-act underline"
            onClick={() => {
              setVisible(!visible);
            }}
          />
        )}
      </div>
      {help && (
        <p id={`${id}-help`} className="text-sm text-soft">
          {help}
        </p>
      )}
      <InputText
        id={id}
        type={isPassword && !visible ? 'password' : 'text'}
        inputMode={INPUT_MODES[kind]}
        autoComplete={autoComplete}
        autoCapitalize={kind === 'text' ? 'words' : 'none'}
        spellCheck={false}
        readOnly={readOnly}
        aria-describedby={
          [help && `${id}-help`, problem && `${id}-problem`].filter(Boolean).join(' ') || undefined
        }
        aria-invalid={wrong || problem !== undefined}
        value={value}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        className={`w-full rounded-xl border border-soft bg-paper px-4 py-3 text-ink ${LOOKS[kind]}`}
      />
      {problem && (
        <p id={`${id}-problem`} className="rounded-xl bg-needbg px-4 py-3 text-need">
          {problem}
        </p>
      )}
    </div>
  );
}
