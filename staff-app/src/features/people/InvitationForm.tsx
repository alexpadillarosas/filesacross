import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  cancelInvitation,
  sendAgain,
  type InvitationLimit,
  type InvitationProblem,
  type Person,
  type Place,
} from '../../api/people';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { isProblem } from '../../shared/emailStates';
import { useLimitText } from '../../shared/useLimitText';

interface InvitationFormProps {
  place: Place;
  invitation: Person;
  onSent: (email: string) => void;
  onCancelled: () => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** One open invitation: correct the address, send it again or cancel it. */
export function InvitationForm(props: InvitationFormProps) {
  const { place, invitation, onSent, onCancelled, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('invite.limit');
  const [email, setEmail] = useState(invitation.email);
  const [reason, setReason] = useState<InvitationProblem | InvitationLimit | 'problem'>();
  const [busy, setBusy] = useState<'sending' | 'cancelling'>();

  async function send() {
    setBusy('sending');
    setReason(undefined);
    const result = await sendAgain(place, invitation, email).catch(() => 'problem' as const);
    if (result === 'sent') {
      onSent(email.trim());
      return;
    }
    end(result);
  }

  async function cancel() {
    setBusy('cancelling');
    setReason(undefined);
    const result = await cancelInvitation(place, invitation.id).catch(() => 'problem' as const);
    if (result === 'cancelled') {
      onCancelled();
      return;
    }
    end(result);
  }

  function end(result: InvitationProblem | InvitationLimit | 'problem' | 'session-changed') {
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    setBusy(undefined);
    setReason(result);
  }

  const text = {
    'email-wrong': t('invite.email-wrong'),
    'email-taken': place.own ? t('team.email-taken') : t('invite.email-taken'),
    'invitation-ended': t('invite.invitation-ended'),
    'form-used': t('invitation.sentSince'),
    'practice-suspended': t('invite.practice-suspended'),
    'temporarily-unavailable': t('invite.temporarily-unavailable'),
    problem: t('invitation.problem'),
  };
  const aboutEmail = reason === 'email-wrong' || reason === 'email-taken';
  const other =
    typeof reason === 'object'
      ? limitText(reason)
      : reason && !aboutEmail
        ? text[reason]
        : undefined;
  // Why the email didn't help comes first. Correcting the address isn't always the answer.
  const why =
    invitation.state === 'EXPIRED' && !isProblem(invitation.emailState)
      ? 'EXPIRED'
      : (invitation.emailState ?? 'NOT_SENT');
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
      <p className="font-semibold wrap-anywhere">{invitation.name}</p>
      <p>{t(`invitation.why.${why}`)}</p>
      <Field
        label={t('invite.email')}
        help={t('invitation.emailHelp')}
        autoComplete="off"
        value={email}
        onChange={setEmail}
        problem={aboutEmail ? text[reason] : undefined}
      />
      {place.own && <p>{t('invitation.becomesYours')}</p>}
      <Problem takesFocus text={other} />
      <MainButton
        label={t(busy === 'sending' ? 'invite.sending' : 'invitation.sendAgain')}
        busy={busy !== undefined}
      />
      <TextButton
        label={t(busy === 'cancelling' ? 'invitation.cancelling' : 'invitation.cancel')}
        busy={busy !== undefined}
        onClick={() => void cancel()}
      />
      <TextButton label={t('invite.toList')} busy={busy !== undefined} onClick={onBack} />
    </form>
  );
}
