import { useEffect, useState, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { emailForm, type EmailFormResult, type FormProgress } from '../../api/signingForms';
import { longDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { unlessSigned } from './unlessSigned';

interface EmailedFormProps {
  practice: string;
  pack: string;
  /** Of whoever is signed in. */
  email: string;
  /** Of the Patient. */
  patientEmail: string | undefined;
  /** Where the last one went that the page knows. Each time that it is loaded is recorded. */
  lastEmail: OpenedRequest['lastEmail'];
  /** There is a newer one, so the page is loaded again. */
  onEmailed: () => void;
  someoneElseSigns: boolean;
  /** A part of the form is signed, so nobody can change it any more. */
  isFrozen: boolean;
  isPatientChecked: boolean;
  progress: FormProgress;
  /** Asks the server again how it stands. */
  onChanged: () => void;
  onSessionChanged: () => void;
}

type Outcome =
  | Exclude<EmailFormResult, { result: 'done' | 'session-changed' | 'email-wrong' }>
  | { result: 'failed' };

/** Whoever can't come to the practice gets a link, and signs at home. */
export function EmailedForm(props: EmailedFormProps) {
  const { practice, pack, email, patientEmail, someoneElseSigns, isPatientChecked } = props;
  const { isFrozen, lastEmail, onEmailed, progress, onChanged, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('emailForm.limit');
  /** Until somebody types, it is the last address, or that of the Patient when they sign. */
  const [typed, setTyped] = useState<string>();
  /** Where this page sent the last one, and what it knew before, until the page is loaded again. */
  const [sent, setSent] = useState<{ to: string; before: string | undefined }>();
  const [busy, setBusy] = useState(false);
  const [isWrong, setWrong] = useState(false);
  const [isDone, setDone] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  const { emailed } = progress;
  const form = emailed?.form;
  const last = lastEmail && lastEmail.form === form ? lastEmail : undefined;
  const isStillUsed = last?.isOffered && !emailed?.problem;
  const offered = isStillUsed ? last.address : someoneElseSigns ? '' : (patientEmail ?? '');
  const address = typed ?? (sent && sent.before === lastEmail?.form ? sent.to : offered);
  /** Once it is signed, the page is loaded again for that. */
  const isNew = form !== undefined && form !== lastEmail?.form && emailed?.state !== 'SIGNED';
  useEffect(() => {
    // Only once for each, also when that fails.
    if (isNew) {
      onEmailed();
    }
  }, [form, isNew, onEmailed]);
  const isLive = emailed?.state === 'SENT' || emailed?.state === 'OPENED';

  async function send() {
    setBusy(true);
    setWrong(false);
    setDone(false);
    setOutcome(undefined);
    const answer = await emailForm(practice, pack, email, address, emailed?.form).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(false);
    switch (answer.result) {
      case 'session-changed':
        onSessionChanged();
        return;
      case 'email-wrong':
        setWrong(true);
        return;
      case 'done':
        setTyped(undefined);
        setSent({ to: address, before: lastEmail?.form });
        setDone(true);
        break;
      default:
        // What was typed stays.
        setTyped(address);
        setOutcome(answer);
    }
    // Also after a failure, because perhaps it left all the same.
    onChanged();
  }

  const onSubmit = (event: SyntheticEvent) => {
    event.preventDefault();
    if (!busy) {
      void send();
    }
  };
  return (
    <div className="grid w-full gap-3 border-t border-line pt-3">
      <h3 className="font-bold">{t('emailForm.heading')}</h3>
      <p className="text-soft">{t('emailForm.help')}</p>
      <LastEmail
        emailed={emailed}
        address={last?.address}
        needsCorrecting={Boolean(progress.correction)}
        isFrozen={isFrozen}
      />
      <p className="text-soft">{t('emailForm.phone')}</p>
      {!isPatientChecked && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('emailForm.notChecked')}</p>
      )}
      <form onSubmit={onSubmit} noValidate className="grid gap-3">
        <Field
          label={t('emailForm.address')}
          value={address}
          autoComplete="off"
          readOnly={busy}
          problem={isWrong ? t('emailForm.email-wrong') : undefined}
          onChange={(value) => {
            setTyped(value);
            setWrong(false);
            setDone(false);
          }}
        />
        {isLive && <p className="text-soft">{t('emailForm.endsLink')}</p>}
        <div className="justify-self-start">
          <MainButton label={t(busy ? 'emailForm.busy' : 'emailForm.send')} busy={busy} />
        </div>
      </form>
      <News text={isDone ? t('emailForm.done') : undefined} />
      <Problem
        text={
          outcome &&
          (outcome.result === 'limit'
            ? limitText(outcome)
            : t(`emailForm.refused.${unlessSigned(outcome.result, isFrozen)}`))
        }
      />
    </div>
  );
}

interface LastEmailProps {
  emailed: FormProgress['emailed'] | undefined;
  /** Or undefined until the page is loaded again. */
  address: string | undefined;
  /** What whoever read the form said is still wrong. */
  needsCorrecting: boolean;
  isFrozen: boolean;
}

/** What became of the last one. Never a code, also when the server knows more than this page. */
function LastEmail({ emailed, address, needsCorrecting, isFrozen }: LastEmailProps) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const isCorrected = emailed?.state === 'RETURNED' && !needsCorrecting;
  const known = isCorrected ? 'RETURNED_BEFORE' : (emailed?.state ?? '');
  // Once nobody can correct anything, something else helps.
  const stuck = `emailForm.stuck.${known}`;
  const state = isFrozen && i18n.exists(stuck) ? stuck : `emailForm.state.${known}`;
  const problem = `emailForm.problem.${emailed?.problem ?? ''}`;
  const day = emailed && longDate(emailed.until, i18n.language);
  return (
    <div aria-live="polite" className="grid gap-3 empty:hidden">
      {emailed && (
        <p className="wrap-anywhere">
          {t(address === undefined ? 'emailForm.emailedBy' : 'emailForm.emailed', {
            address,
            name: emailed.by ?? t('emailForm.somebody'),
            moment: momentText(emailed.at),
          })}{' '}
          {i18n.exists(state) && t(state as 'emailForm.state.SENT', { day })}
        </p>
      )}
      {emailed?.endsSoon && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('emailForm.endsSoon')}</p>
      )}
      {emailed?.state !== 'SIGNED' && i18n.exists(problem) && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(problem as 'emailForm.problem.RETURNED')}
        </p>
      )}
    </div>
  );
}
