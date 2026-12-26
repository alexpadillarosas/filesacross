import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { signOut } from '../../api/session';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';

export function SignOut({ onSignedOut }: { onSignedOut: () => void }) {
  const { t } = useTranslation();
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);

  async function send() {
    setBusy(true);
    setFailed(false);
    try {
      await signOut(AbortSignal.timeout(20_000));
      onSignedOut();
    } catch {
      setFailed(true);
      setBusy(false);
    }
  }

  return (
    <div className="grid gap-5 print:hidden">
      <Problem text={failed ? t('home.signOutFailed') : undefined} />
      <MainButton label={t('home.signOut')} busy={busy} onClick={() => void send()} />
    </div>
  );
}
