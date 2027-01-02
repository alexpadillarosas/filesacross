import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { openSignedForm, type SignedForm, type SignedFormResult } from '../../api/signedForms';
import { Problem } from '../../shared/Problem';
import { saveFile } from '../../shared/saveFile';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { EmailedTo } from './EmailedTo';
import { useDeviceText } from './useDeviceText';

interface SignedFormFileProps {
  practice: string;
  pack: string;
  /** Of whoever is signed in. */
  email: string;
  /** Of one of its Requests, for the name of the file. It never names the Patient. */
  reference: string;
  signed: SignedForm;
  /** When it takes the place of what had the focus. */
  startsWithFocus?: boolean;
  onSessionChanged: () => void;
}

type Outcome =
  | Exclude<SignedFormResult, { result: 'done' | 'session-changed' }>
  | { result: 'failed' | 'saved' };

/** What was signed. It is saved and not shown here, so that nothing in it can run here. */
export function SignedFormFile(props: SignedFormFileProps) {
  const { practice, pack, email, reference, signed, startsWithFocus, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const deviceText = useDeviceText();
  const limitText = useLimitText('signedForm.limit');
  const [busy, setBusy] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  const how = `signedForm.${signed.method}`;
  const facts = { moment: momentText(signed.at), device: deviceText(signed.device) };

  async function save() {
    setBusy(true);
    setOutcome(undefined);
    const answer = await openSignedForm(practice, pack, email).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(false);
    if (answer.result === 'done') {
      saveFile(answer.shown, t('signedForm.file', { reference }));
      setOutcome({ result: 'saved' });
    } else if (answer.result === 'session-changed') {
      onSessionChanged();
    } else {
      setOutcome(answer);
    }
  }

  return (
    <section className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('signedForm.heading')}</h2>
      <p>{i18n.exists(how) ? t(how as 'signedForm.DRAWN', facts) : t('signedForm.OTHER', facts)}</p>
      <EmailedTo of={signed.emailedTo} />
      <p className="text-soft">{t('signedForm.help')}</p>
      <TextButton
        label={t(busy ? 'signedForm.busy' : 'signedForm.save')}
        busy={busy}
        startsWithFocus={startsWithFocus ?? false}
        onClick={() => void save()}
      />
      <p aria-live="polite">{outcome?.result === 'saved' && t('signedForm.saved')}</p>
      <Problem
        text={
          !outcome || outcome.result === 'saved'
            ? undefined
            : outcome.result === 'limit'
              ? limitText(outcome)
              : t(`signedForm.refused.${outcome.result}`)
        }
      />
    </section>
  );
}
