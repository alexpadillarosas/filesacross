import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { forgetComputers } from '../../api/computers';
import { MainButton } from '../../shared/MainButton';

/** "Forget all my computers", for a person who lost one or used a shared one. */
export function ForgetComputers({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t } = useTranslation();
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<'forgotten' | 'problem'>();

  async function send() {
    setBusy(true);
    setResult(undefined);
    const answer = await forgetComputers().catch(() => 'problem' as const);
    if (answer === 'session-changed') {
      onSessionChanged();
      return;
    }
    setBusy(false);
    setResult(answer);
  }

  const text = { forgotten: t('forget.done'), problem: t('forget.failed') };
  const colours = result === 'problem' ? 'bg-needbg text-need' : 'bg-okbg text-ok';
  return (
    <section className="grid gap-5">
      <h2 className="font-bold">{t('forget.title')}</h2>
      <p>{t('forget.help')}</p>
      <p aria-live="polite" className={result && `rounded-xl px-4 py-3 ${colours}`}>
        {result && text[result]}
      </p>
      <MainButton
        label={t(busy ? 'forget.sending' : 'forget.submit')}
        busy={busy}
        onClick={() => void send()}
      />
    </section>
  );
}
