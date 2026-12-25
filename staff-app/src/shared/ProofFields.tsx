import { useTranslation } from 'react-i18next';
import type { Typed } from '../api/passkeys';
import { isCode } from './code';
import { Field } from './Field';

export const NOTHING_TYPED: Typed = { password: '', code: '' };
export const isComplete = ({ password, code }: Typed) => password !== '' && isCode(code);

interface ProofFieldsProps {
  typed: Typed;
  onChange: (typed: Typed) => void;
  incomplete: boolean;
}

/** The password and a code, which a signed-in person shows again before an important change. */
export function ProofFields({ typed, onChange, incomplete }: ProofFieldsProps) {
  const { t } = useTranslation();
  return (
    <>
      <Field
        kind="password"
        label={t('signIn.password')}
        autoComplete="current-password"
        value={typed.password}
        onChange={(password) => {
          onChange({ ...typed, password });
        }}
        wrong={incomplete && !typed.password}
      />
      <Field
        kind="code"
        label={t('signIn.code')}
        help={t('renew.codeHelp')}
        autoComplete="one-time-code"
        value={typed.code}
        onChange={(code) => {
          onChange({ ...typed, code });
        }}
        wrong={incomplete && !isCode(typed.code)}
      />
    </>
  );
}
