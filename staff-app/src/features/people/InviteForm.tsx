import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  invite,
  type InvitationLimit,
  type InvitationProblem,
  type Place,
  type TeamRole,
  type WrongField,
} from '../../api/people';
import { Choice } from '../../shared/Choice';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';

interface InviteFormProps {
  place: Place;
  onSent: (email: string) => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** A new Practice Admin, or somebody with either role. The server decides about every field. */
export function InviteForm({ place, onSent, onSessionChanged, onBack }: InviteFormProps) {
  const { t } = useTranslation();
  const limitText = useLimitText('invite.limit');
  const [form] = useState(() => crypto.randomUUID());
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [role, setRole] = useState<TeamRole | ''>('');
  const [reason, setReason] = useState<InvitationProblem | InvitationLimit | 'problem'>();
  const [wrong, setWrong] = useState<readonly WrongField[]>([]);
  const [busy, setBusy] = useState(false);

  async function send() {
    setBusy(true);
    setReason(undefined);
    setWrong([]);
    const result = await invite(place, { form, name, email, role }).catch(() => 'problem' as const);
    if (result === 'sent') {
      onSent(email.trim());
      return;
    }
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    setBusy(false);
    if (typeof result === 'object' && 'wrong' in result) {
      setWrong(result.wrong);
    } else {
      setReason(result);
    }
  }

  const problemOf = (...fields: WrongField[]) => {
    const found = wrong.find((one) => fields.includes(one));
    return found && t(`invite.wrong.${found}`);
  };
  const taken = place.own ? t('team.email-taken') : t('invite.email-taken');
  const nameProblem = problemOf('NAME_MISSING', 'NAME_TOO_LONG');
  const emailProblem = reason === 'email-taken' ? taken : problemOf('EMAIL_WRONG');
  const other =
    typeof reason === 'object'
      ? limitText(reason)
      : reason && reason !== 'email-taken'
        ? t(`invite.${reason}`)
        : undefined;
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
        problem={nameProblem}
      />
      <Field
        label={t('invite.email')}
        help={t('invite.emailHelp')}
        autoComplete="off"
        value={email}
        onChange={setEmail}
        problem={emailProblem}
        problemTakesFocus={!nameProblem}
      />
      {place.own && (
        <Choice
          label={t('team.role')}
          help={t('team.roleHelp')}
          value={role}
          none={t('team.chooseRole')}
          options={[
            { value: 'STAFF', label: t('people.role.STAFF') },
            { value: 'PRACTICE_ADMIN', label: t('people.role.PRACTICE_ADMIN') },
          ]}
          onChange={setRole}
          problem={problemOf('ROLE_MISSING')}
          problemTakesFocus={!nameProblem && !emailProblem}
        />
      )}
      <Problem takesFocus text={other} />
      <MainButton label={t(busy ? 'invite.sending' : 'invite.submit')} busy={busy} />
      {/* Not while something is being sent, so that its answer still finds this form. */}
      <TextButton label={t('invite.toList')} busy={busy} onClick={onBack} />
    </form>
  );
}
