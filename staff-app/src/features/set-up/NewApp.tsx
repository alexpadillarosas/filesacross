import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { finishNewApp, openNewApp } from '../../api/newApp';
import type { OpenedSetUp } from '../../api/setUp';
import { digitsOf, isCode } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { AppKey } from './AppKey';

interface NewAppProps {
  onStep: (step: string) => void;
  onChanged: () => void;
}

/**
 * A new authenticator app after a recovery code.
 *
 * @param onStep when what is shown under the same title changes
 * @param onChanged the app is connected, or the session isn't what it was
 */
export function NewApp({ onStep, onChanged }: NewAppProps) {
  const { t } = useTranslation();
  const [account, setAccount] = useState<OpenedSetUp>();
  const [code, setCode] = useState('');
  const [reason, setReason] = useState<'wrong-code' | 'key-replaced' | 'problem'>();
  const [busy, setBusy] = useState(false);

  // Only when asked, because each opening makes the key of another tab useless.
  async function open() {
    setBusy(true);
    setReason(undefined);
    const opened = await openNewApp().catch(() => undefined);
    if (opened === 'session-changed') {
      onChanged();
      return;
    }
    setBusy(false);
    if (opened) {
      setAccount(opened);
      onStep('key');
      setCode('');
    } else {
      setReason('problem');
    }
  }

  async function finish() {
    if (!isCode(code)) {
      setReason('wrong-code');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await finishNewApp(digitsOf(code)).catch(() => 'problem' as const);
    if (result === 'connected' || result === 'session-changed') {
      onChanged();
      return;
    }
    setBusy(false);
    setReason(result);
    if (result !== 'problem') {
      setCode('');
    }
    if (result === 'key-replaced') {
      setAccount(undefined);
      onStep('start');
    }
  }

  const text = {
    'wrong-code': t('setUp.wrong-code'),
    'key-replaced': t('newApp.replaced'),
    problem: t('status.problem'),
  };
  if (!account) {
    return (
      <>
        <p>{t('newApp.why')}</p>
        <Problem text={reason && text[reason]} />
        <MainButton
          label={t(busy ? 'newApp.opening' : 'newApp.open')}
          busy={busy}
          onClick={() => void open()}
        />
      </>
    );
  }
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void finish();
        }
      }}
    >
      <AppKey account={account} />
      <h2 className="font-bold">{t('newApp.confirm')}</h2>
      <Field
        kind="code"
        label={t('setUp.code')}
        autoComplete="one-time-code"
        value={code}
        onChange={setCode}
        wrong={reason === 'wrong-code'}
      />
      <Problem text={reason && text[reason]} />
      <MainButton label={t(busy ? 'newApp.sending' : 'newApp.submit')} busy={busy} />
      <TextButton
        label={t('newApp.again')}
        onClick={() => {
          if (!busy) {
            void open();
          }
        }}
      />
    </form>
  );
}
