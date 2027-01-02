import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { makeNewCodes, type NewCodes } from '../../api/recoveryCodes';
import { digitsOf, isCode } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

interface RenewCodesProps {
  onMade: (made: NewCodes) => void;
  onSessionChanged: () => void;
}

/** A signed-in person asks for a new set of recovery codes. */
export function RenewCodes({ onMade, onSessionChanged }: RenewCodesProps) {
  const { t } = useTranslation();
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [reason, setReason] = useState<'incomplete' | 'refused' | 'too-many-tries' | 'problem'>();
  const [busy, setBusy] = useState(false);

  async function send() {
    // The server would count it as a wrong try.
    if (!password || !isCode(code)) {
      setReason('incomplete');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await makeNewCodes(password, digitsOf(code)).catch(() => 'problem' as const);
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (typeof result === 'object') {
      onMade(result);
      return;
    }
    setBusy(false);
    setReason(result);
    // Without an answer the code may be used up, and each one works only once.
    setCode('');
  }

  const text = {
    incomplete: t('renew.incomplete'),
    refused: t('renew.refused'),
    'too-many-tries': t('signIn.too-many-tries'),
    problem: t('renew.problem'),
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
      <h2 className="font-bold">{t('renew.title')}</h2>
      <p>{t('renew.help')}</p>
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
        help={t('renew.codeHelp')}
        autoComplete="one-time-code"
        value={code}
        onChange={setCode}
        wrong={reason === 'incomplete' && !isCode(code)}
      />
      <Problem text={reason && text[reason]} />
      <MainButton label={t(busy ? 'recovery.making' : 'renew.submit')} busy={busy} />
    </form>
  );
}
