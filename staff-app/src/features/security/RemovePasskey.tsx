import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { removePasskey, type Passkey } from '../../api/passkeys';
import { digitsOf } from '../../shared/code';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { isComplete, NOTHING_TYPED, ProofFields } from '../../shared/ProofFields';
import { TextButton } from '../../shared/TextButton';
import { usePasskeyText, type PasskeyReason } from '../../shared/usePasskeyText';

interface RemovePasskeyProps {
  passkey: Passkey;
  /** Whether only passkeys let the person in, so that one of them confirms this. */
  complete: boolean;
  onRemoved: () => void;
  onSessionChanged: () => void;
  /** Something else confirms it by now, so the page must show the new list first. */
  onListChanged: () => void;
  onBack: () => void;
}

/** The question before a passkey is removed. */
export function RemovePasskey(props: RemovePasskeyProps) {
  const { passkey, complete, onRemoved, onSessionChanged, onListChanged, onBack } = props;
  const { t } = useTranslation();
  const textOf = usePasskeyText();
  const [typed, setTyped] = useState(NOTHING_TYPED);
  const [reason, setReason] = useState<PasskeyReason>();
  const [busy, setBusy] = useState(false);

  async function send() {
    if (!complete && !isComplete(typed)) {
      setReason('incomplete');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const answer = await removePasskey(
      passkey.id,
      complete ? undefined : { ...typed, code: digitsOf(typed.code) },
    ).catch(() => 'problem' as const);
    if (answer === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (answer === 'list-changed') {
      onListChanged();
      return;
    }
    // Perhaps an earlier try without an answer worked, or another tab.
    if (answer === 'removed' || answer === 'not-found') {
      onRemoved();
      return;
    }
    setBusy(false);
    setReason(answer);
    setTyped({ ...typed, code: '' });
  }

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
      <p className="wrap-anywhere">{t('passkeys.removeHelp', { name: passkey.name })}</p>
      {passkey.ofThisSession && <p>{t('passkeys.removeEndsSession')}</p>}
      {complete ? (
        <p>{t('passkeys.confirmHelp')}</p>
      ) : (
        <ProofFields typed={typed} onChange={setTyped} incomplete={reason === 'incomplete'} />
      )}
      <Problem text={reason && textOf(reason)} />
      <MainButton label={t(busy ? 'passkeys.waiting' : 'passkeys.remove')} busy={busy} />
      <TextButton label={t('newPassword.back')} busy={busy} onClick={onBack} />
    </form>
  );
}
