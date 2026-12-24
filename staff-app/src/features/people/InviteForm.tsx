import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { invite, type InvitationProblem } from '../../api/people';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';

interface InviteFormProps {
  practice: string;
  onSent: (email: string) => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** A name and an email address for a new Practice Admin. The server decides about both. */
export function InviteForm({ practice, onSent, onSessionChanged, onBack }: InviteFormProps) {
  const { t } = useTranslation();
  const [form] = useState(() => crypto.randomUUID());
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [reason, setReason] = useState<InvitationProblem | 'problem'>();
  const [busy, setBusy] = useState(false);

  async function send() {
    setBusy(true);
    setReason(undefined);
    const result = await invite(practice, { form, name, email }).catch(() => 'problem' as const);
    if (result === 'sent') {
      onSent(email.trim());
      return;
    }
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    setBusy(false);
    setReason(result);
  }

  const text = reason && t(`invite.${reason}`);
  const aboutName = reason === 'name-missing' || reason === 'name-too-long';
  const aboutEmail = reason === 'email-wrong' || reason === 'email-taken';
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
      <p>{t('invite.help')}</p>
      <Field
        kind="text"
        label={t('invite.name')}
        autoComplete="off"
        value={name}
        onChange={setName}
        problem={aboutName ? text : undefined}
      />
      <Field
        label={t('invite.email')}
        help={t('invite.emailHelp')}
        autoComplete="off"
        value={email}
        onChange={setEmail}
        problem={aboutEmail ? text : undefined}
      />
      <Problem takesFocus text={aboutName || aboutEmail ? undefined : text} />
      <MainButton label={t(busy ? 'invite.sending' : 'invite.submit')} busy={busy} />
      {/* Not while something is being sent, so that its answer still finds this form. */}
      <TextButton label={t('invite.toList')} busy={busy} onClick={onBack} />
    </form>
  );
}
