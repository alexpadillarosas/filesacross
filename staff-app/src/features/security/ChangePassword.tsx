import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { changePassword, type PasswordLimit, type PasswordProblem } from '../../api/password';
import { digitsOf, isCode } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';

interface ChangePasswordProps {
  /** Of whoever is signed in. */
  email: string | undefined;
  onChanged: () => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** A signed-in person chooses another password. The code is needed on a remembered computer too. */
export function ChangePassword(props: ChangePasswordProps) {
  const { email, onChanged, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('newPassword.limit');
  const [password, setPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [code, setCode] = useState('');
  const [reason, setReason] = useState<
    'incomplete' | PasswordProblem | PasswordLimit | 'problem'
  >();
  const [busy, setBusy] = useState(false);

  async function send() {
    // The server would count it as a wrong try.
    if (!password || !newPassword || !isCode(code)) {
      setReason('incomplete');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await changePassword(password, digitsOf(code), newPassword).catch(
      () => 'problem' as const,
    );
    if (result === 'changed') {
      onChanged();
      return;
    }
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    setBusy(false);
    setReason(result);
    // Each code works only once, and without an answer it may be used up.
    if (result === 'refused' || result === 'password-same' || result === 'problem') {
      setCode('');
    }
  }

  const texts = {
    incomplete: t('newPassword.incomplete'),
    refused: t('renew.refused'),
    'too-many-tries': t('signIn.too-many-tries'),
    problem: t('newPassword.problem'),
  };
  const ofNew = {
    'password-too-short': t('setUp.password-too-short'),
    'password-too-long': t('setUp.password-too-long'),
    'password-same': t('newPassword.password-same'),
  };
  const aboutNew =
    reason === 'password-too-short' || reason === 'password-too-long' || reason === 'password-same';
  const other =
    typeof reason === 'object'
      ? limitText(reason)
      : reason && !aboutNew
        ? texts[reason]
        : undefined;
  const incomplete = reason === 'incomplete';
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void send();
        }
      }}
    >
      <p>{t('newPassword.help')}</p>
      {/* So that a password manager saves the password with its account. */}
      <input type="text" autoComplete="username" value={email ?? ''} readOnly hidden />
      <Field
        kind="password"
        label={t('newPassword.current')}
        autoComplete="current-password"
        value={password}
        onChange={setPassword}
        wrong={incomplete && !password}
      />
      <Field
        kind="password"
        label={t('setUp.password')}
        help={t('setUp.passwordHelp')}
        autoComplete="new-password"
        value={newPassword}
        onChange={setNewPassword}
        wrong={incomplete && !newPassword}
        problem={aboutNew ? ofNew[reason] : undefined}
      />
      <Field
        kind="code"
        label={t('signIn.code')}
        help={t('renew.codeHelp')}
        autoComplete="one-time-code"
        value={code}
        onChange={setCode}
        wrong={incomplete && !isCode(code)}
      />
      <Problem text={other} />
      <MainButton label={t(busy ? 'newPassword.sending' : 'newPassword.submit')} busy={busy} />
      <TextButton label={t('newPassword.back')} busy={busy} onClick={onBack} />
    </form>
  );
}
