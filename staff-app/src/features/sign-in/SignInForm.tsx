import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findThisComputer, isNotRemembered } from '../../api/computers';
import { signInWithPasskey } from '../../api/passkeys';
import { signIn, type Proof } from '../../api/session';
import { digitsOf, isCode, isRecoveryCode } from '../../shared/code';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { usePasskeyText, type PasskeyReason } from '../../shared/usePasskeyText';

type Method = 'code' | 'recovery' | 'remembered';
type Reason = 'incomplete' | 'refused' | 'too-many-tries' | 'problem';

const askServer = () => findThisComputer(AbortSignal.timeout(20_000));

interface SignInFormProps {
  /** With whether somebody wanted this computer remembered, and it wasn't. */
  onSignedIn: (isForgotten: boolean) => void;
}

export function SignInForm({ onSignedIn }: SignInFormProps) {
  const { t } = useTranslation();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [recoveryCode, setRecoveryCode] = useState('');
  const [remember, setRemember] = useState(false);
  const [remembered, setRemembered] = useState(false);
  /** Not when the settings let nobody do that. */
  const [canRemember, setCanRemember] = useState(true);
  const [chosen, setChosen] = useState<'code' | 'recovery'>();
  const [reason, setReason] = useState<{ why: Reason; method: Method }>();
  const [passkeyReason, setPasskeyReason] = useState<PasskeyReason>();
  const passkeyText = usePasskeyText();
  const [busy, setBusy] = useState(false);
  const method: Method = chosen ?? (remembered ? 'remembered' : 'code');

  useEffect(() => {
    let closed = false;
    void askServer().then((answer) => {
      if (!closed) {
        setRemembered(answer.remembered);
        setCanRemember(answer.possible);
      }
    });
    return () => {
      closed = true;
    };
  }, []);

  const complete = { code: isCode(code), recovery: isRecoveryCode(recoveryCode), remembered: true };
  const proofs: Record<Method, Proof> = {
    code: { code: digitsOf(code), remember },
    recovery: { recoveryCode },
    remembered: 'remembered-computer',
  };

  async function sendPasskey() {
    setBusy(true);
    setReason(undefined);
    setPasskeyReason(undefined);
    const result = await signInWithPasskey().catch(() => 'problem' as const);
    if (result === 'signed-in') {
      onSignedIn(false);
      return;
    }
    setBusy(false);
    setPasskeyReason(result);
  }

  async function send() {
    setPasskeyReason(undefined);
    // The server would count it as a wrong try.
    if (!email.trim() || !password || !complete[method]) {
      setReason({ why: 'incomplete', method });
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await signIn(email, password, proofs[method], AbortSignal.timeout(20_000)).catch(
      () => 'problem' as const,
    );
    if (result === 'signed-in') {
      onSignedIn(method === 'code' && remember && (await isNotRemembered()));
      return;
    }
    if (method === 'remembered') {
      // Perhaps not any more, and then the code is asked.
      setRemembered((await askServer()).remembered);
    }
    setBusy(false);
    setReason({ why: result, method });
    // Without an answer the code may be used up, and each one works only once.
    if (result === 'refused' || result === 'problem') {
      setCode('');
    }
    if (result === 'problem') {
      setRecoveryCode('');
    }
  }

  /** Without a choice, a computer that is remembered needs only the password. */
  function choose(next: 'code' | 'recovery' | undefined) {
    // What is being sent belongs to the method that is shown.
    if (!busy) {
      setChosen(next);
      setReason(undefined);
    }
  }

  const texts = {
    incomplete: {
      code: t('signIn.incomplete'),
      recovery: t('signIn.incompleteRecovery'),
      remembered: t('signIn.incompleteRemembered'),
    },
    refused: {
      code: t('signIn.refused'),
      recovery: t('signIn.refusedRecovery'),
      remembered: t('signIn.refusedRemembered'),
    },
  };
  function textOf({ why, method }: { why: Reason; method: Method }) {
    switch (why) {
      case 'incomplete':
      case 'refused':
        return texts[why][method];
      case 'too-many-tries':
        return t('signIn.too-many-tries');
      case 'problem':
        return t(method === 'recovery' ? 'signIn.problemRecovery' : 'status.problem');
    }
  }
  const incomplete = reason?.why === 'incomplete';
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
        wrong={incomplete && !email.trim()}
      />
      <Field
        kind="password"
        label={t('signIn.password')}
        autoComplete="current-password"
        value={password}
        onChange={setPassword}
        wrong={incomplete && !password}
      />
      {method === 'code' && (
        <>
          <Field
            kind="code"
            label={t('signIn.code')}
            help={t('signIn.codeHelp')}
            autoComplete="one-time-code"
            value={code}
            onChange={(typed) => {
              setCode(typed);
              // The answer about this computer can come later, and must not take the field away.
              setChosen('code');
            }}
            wrong={incomplete && !complete.code}
          />
          {canRemember && (
            <Tick
              label={t('signIn.remember')}
              help={t('signIn.rememberHelp')}
              checked={remember}
              onChange={setRemember}
            />
          )}
        </>
      )}
      {method === 'recovery' && (
        <Field
          kind="recovery"
          label={t('signIn.recoveryCode')}
          help={t('signIn.recoveryHelp')}
          autoComplete="off"
          value={recoveryCode}
          onChange={setRecoveryCode}
          wrong={incomplete && !complete.recovery}
        />
      )}
      {method === 'remembered' && <p className="text-soft">{t('signIn.remembered')}</p>}
      <Problem text={reason ? textOf(reason) : passkeyReason && passkeyText(passkeyReason)} />
      <MainButton label={t(busy ? 'signIn.sending' : 'signIn.submit')} busy={busy} />
      {remembered && method !== 'remembered' && (
        <TextButton
          label={t('signIn.useRemembered')}
          onClick={() => {
            choose(undefined);
          }}
        />
      )}
      {method !== 'code' && (
        <TextButton
          label={t('signIn.useCode')}
          onClick={() => {
            choose('code');
          }}
        />
      )}
      {method !== 'recovery' && (
        <TextButton
          label={t('signIn.useRecovery')}
          onClick={() => {
            choose('recovery');
          }}
        />
      )}
      <p className="text-sm text-soft">{t('signIn.passwordLost')}</p>
      <div className="grid gap-1">
        <TextButton label={t('passkeys.signIn')} busy={busy} onClick={() => void sendPasskey()} />
        <p className="text-sm text-soft">{t('passkeys.signInHelp')}</p>
      </div>
    </form>
  );
}
