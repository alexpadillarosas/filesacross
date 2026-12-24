import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { finishSetUp, type OpenedSetUp } from '../../api/setUp';
import { digitsOf } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { authenticatorAddress } from './address';
import { QrCode } from './QrCode';

type Reason = 'password-too-short' | 'password-too-long' | 'wrong-code' | 'problem';

interface SetUpFormProps {
  token: string;
  account: OpenedSetUp;
  onEnd: (result: 'done' | 'maybe-done' | 'link-refused') => void;
}

export function SetUpForm({ token, account, onEnd }: SetUpFormProps) {
  const { t } = useTranslation();
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [reason, setReason] = useState<Reason>();
  const [busy, setBusy] = useState(false);
  // A try without an answer may have worked, and then the link is used up.
  const [unanswered, setUnanswered] = useState(false);

  async function send() {
    setBusy(true);
    setReason(undefined);
    const result = await finishSetUp(token, password, digitsOf(code)).catch(
      () => 'problem' as const,
    );
    if (result === 'finished') {
      onEnd('done');
      return;
    }
    if (result === 'link-refused') {
      onEnd(unanswered ? 'maybe-done' : result);
      return;
    }
    if (result === 'problem') {
      setUnanswered(true);
    }
    setBusy(false);
    setReason(result);
    if (result === 'wrong-code') {
      setCode('');
    }
  }

  const text = {
    'password-too-short': t('setUp.password-too-short'),
    'password-too-long': t('setUp.password-too-long'),
    'wrong-code': t('setUp.wrong-code'),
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
      <p className="break-words text-soft">{t('setUp.account', { email: account.email })}</p>

      <h2 className="font-bold">{t('setUp.scan')}</h2>
      <p>{t('setUp.scanHelp')}</p>
      <QrCode
        text={authenticatorAddress(t('product'), account.email, account.key)}
        label={t('setUp.picture')}
      />
      <p>
        {t('setUp.keyHelp')}{' '}
        <code className="block pt-1 font-mono font-semibold">
          {account.key.match(/.{1,4}/g)?.join(' ')}
        </code>
      </p>

      <h2 className="font-bold">{t('setUp.choose')}</h2>
      {/* So that a password manager saves the password with its account. */}
      <input type="text" autoComplete="username" value={account.email} readOnly hidden />
      <Field
        kind="password"
        label={t('setUp.password')}
        help={t('setUp.passwordHelp')}
        autoComplete="new-password"
        value={password}
        onChange={setPassword}
        wrong={reason === 'password-too-short' || reason === 'password-too-long'}
      />

      <h2 className="font-bold">{t('setUp.confirm')}</h2>
      <Field
        kind="code"
        label={t('setUp.code')}
        autoComplete="one-time-code"
        value={code}
        onChange={setCode}
        wrong={reason === 'wrong-code'}
      />
      <Problem text={reason && text[reason]} />
      <MainButton label={t(busy ? 'setUp.sending' : 'setUp.submit')} busy={busy} />
    </form>
  );
}
