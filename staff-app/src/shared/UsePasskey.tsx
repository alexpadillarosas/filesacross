import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { firstUse, type Refusal, type Where } from '../api/passkeys';
import type { MadePasskey } from './MakePasskey';
import { MainButton } from './MainButton';
import { Problem } from './Problem';
import { TextButton } from './TextButton';
import { usePasskeyText, type PasskeyReason } from './usePasskeyText';

interface UsePasskeyProps {
  where: Where;
  passkey: MadePasskey;
  /** After it, everything else that let this person in stops working for good. */
  endsOldWay: boolean;
  onUsed: (finished: boolean) => void;
  /** "not-found": it was used before, or removed. "list-changed": the warning isn't true any more. */
  onEnd: (reason: 'session-changed' | 'link-refused' | 'not-found' | 'list-changed') => void;
  /** Whether it may have worked although no answer came. Said before the server is asked. */
  onUnsure?: (unsure: boolean) => void;
  onBack?: () => void;
  /** Offered once it didn't work, because it may never work with this device. */
  onStartAgain?: () => void;
}

/** A new passkey counts only when somebody has signed in with it. */
export function UsePasskey(props: UsePasskeyProps) {
  const { where, passkey, endsOldWay, onUsed, onEnd, onUnsure, onBack, onStartAgain } = props;
  const { t } = useTranslation();
  const textOf = usePasskeyText();
  const [reason, setReason] = useState<PasskeyReason>();
  const [busy, setBusy] = useState(false);
  const lost = useRef(false);

  async function send() {
    setBusy(true);
    setReason(undefined);
    onUnsure?.(true);
    const answer: { finished: boolean } | Refusal | PasskeyReason = await firstUse(
      where,
      passkey.id,
      endsOldWay,
    ).catch(() => 'problem' as const);
    lost.current = answer === 'problem' || (lost.current && answer === 'session-changed');
    onUnsure?.(lost.current);
    setBusy(false);
    if (typeof answer === 'object') {
      onUsed(answer.finished);
    } else if (
      answer === 'session-changed' ||
      answer === 'link-refused' ||
      answer === 'not-found' ||
      answer === 'list-changed'
    ) {
      onEnd(answer);
    } else {
      setReason(answer);
    }
  }

  return (
    <section className="grid gap-5">
      <p className="wrap-anywhere">{t('passkeys.useHelp', { name: passkey.name })}</p>
      {endsOldWay && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('passkeys.endsOldWay')}</p>
      )}
      <Problem text={reason && textOf(reason)} takesFocus />
      <MainButton
        label={t(busy ? 'passkeys.waiting' : 'passkeys.use')}
        busy={busy}
        onClick={() => void send()}
      />
      {onStartAgain && reason && (
        <TextButton label={t('passkeys.again')} busy={busy} onClick={onStartAgain} />
      )}
      {onBack && <TextButton label={t('newPassword.back')} busy={busy} onClick={onBack} />}
    </section>
  );
}
