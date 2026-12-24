import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { signIn } from '../../api/session';
import { digitsOf, isCode } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

type Reason = 'incomplete' | 'refused' | 'too-many-tries' | 'problem';

export function SignInForm({ onSignedIn }: { onSignedIn: () => void }) {
  const { t } = useTranslation();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [reason, setReason] = useState<Reason>();
  const [busy, setBusy] = useState(false);

  async function send() {
    // The server would count it as a wrong try.
    if (!email.trim() || !password || !isCode(code)) {
      setReason('incomplete');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await signIn(email, password, digitsOf(code), AbortSignal.timeout(20_000)).catch(
      () => 'problem' as const,
    );
    setBusy(false);
    if (result === 'signed-in') {
      onSignedIn();
      return;
    }
    setReason(result);
    // Without an answer the code may be used up, and each one works only once.
    if (result === 'refused' || result === 'problem') {
      setCode('');
    }
  }

  const text = {
    incomplete: t('signIn.incomplete'),
    refused: t('signIn.refused'),
    'too-many-tries': t('signIn.too-many-tries'),
    problem: t('status.problem'),
  };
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
      <Field
        label={t('signIn.email')}
        autoComplete="username"
        value={email}
        onChange={setEmail}
        wrong={reason === 'incomplete' && !email.trim()}
      />
      <Field
        kind="password"
        label={t('signIn.password')}
        autoComplete="current-password"
        value={password}
        onChange={setPassword}
        wrong={reason === 'incomplete' && !password}
      />
      <Field
        kind="code"
        label={t('signIn.code')}
        help={t('signIn.codeHelp')}
        autoComplete="one-time-code"
        value={code}
        onChange={setCode}
        wrong={reason === 'incomplete' && !isCode(code)}
      />
      <Problem text={reason && text[reason]} />
      <MainButton label={t(busy ? 'signIn.sending' : 'signIn.submit')} busy={busy} />
    </form>
  );
}
