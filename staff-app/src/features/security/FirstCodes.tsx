import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { makeFirstCodes, type NewCodes } from '../../api/recoveryCodes';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { SaveCodes } from './SaveCodes';

interface FirstCodesProps {
  onStep: (step: string) => void;
  onChanged: () => void;
}

/**
 * The last step of a sign-in without recovery codes.
 *
 * @param onStep when what is shown under the same title changes
 * @param onChanged the codes are saved, or the session isn't what it was
 */
export function FirstCodes({ onStep, onChanged }: FirstCodesProps) {
  const { t } = useTranslation();
  const [made, setMade] = useState<NewCodes>();
  const [reason, setReason] = useState<'replaced' | 'problem'>();
  const [busy, setBusy] = useState(false);

  // Only when asked, because new codes make the ones in another tab useless.
  async function make() {
    setBusy(true);
    setReason(undefined);
    const result = await makeFirstCodes().catch(() => undefined);
    if (result === 'session-changed') {
      onChanged();
      return;
    }
    setBusy(false);
    setMade(result);
    setReason(result ? undefined : 'problem');
    if (result) {
      onStep('codes');
    }
  }

  if (made) {
    return (
      <SaveCodes
        made={made}
        onEnd={(result) => {
          if (result === 'replaced') {
            setMade(undefined);
            setReason(result);
            onStep('start');
          } else {
            onChanged();
          }
        }}
      />
    );
  }
  const text = { replaced: t('recovery.replaced'), problem: t('status.problem') };
  return (
    <>
      <p>{t('recovery.why')}</p>
      <Problem text={reason && text[reason]} />
      <MainButton
        label={t(busy ? 'recovery.making' : 'recovery.show')}
        busy={busy}
        onClick={() => void make()}
      />
    </>
  );
}
