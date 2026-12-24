import { Button } from 'primereact/button';
import { InputText } from 'primereact/inputtext';
import { useId, useState, type HTMLInputAutoCompleteAttribute } from 'react';
import { useTranslation } from 'react-i18next';

interface FieldProps {
  label: string;
  help?: string;
  value: string;
  onChange: (value: string) => void;
  autoComplete: HTMLInputAutoCompleteAttribute;
  /** "code" is for the digits of an authenticator app, "recovery" for a recovery code. */
  kind?: 'email' | 'password' | 'code' | 'recovery';
  wrong?: boolean;
}

const LOOKS = {
  email: '',
  password: '',
  code: 'text-center text-2xl tracking-widest',
  recovery: 'font-mono',
};

/** A text field with its label. A password can be shown. */
export function Field(props: FieldProps) {
  const { label, help, value, onChange, autoComplete, kind = 'email', wrong = false } = props;
  const { t } = useTranslation();
  const id = useId();
  const [visible, setVisible] = useState(false);
  const isPassword = kind === 'password';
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
        inputMode={kind === 'email' ? 'email' : kind === 'code' ? 'numeric' : undefined}
        autoComplete={autoComplete}
        autoCapitalize="none"
        spellCheck={false}
        aria-describedby={help && `${id}-help`}
        aria-invalid={wrong}
        value={value}
        onChange={(event) => {
          onChange(event.target.value);
        }}
        className={`w-full rounded-xl border border-soft bg-paper px-4 py-3 text-ink ${LOOKS[kind]}`}
      />
    </div>
  );
}
