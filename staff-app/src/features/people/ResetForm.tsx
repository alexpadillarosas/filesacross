import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { isReset, type Person, type Place } from '../../api/people';
import { resetPerson, type ResetLimit, type ResetProblem } from '../../api/resets';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { isHopeless } from '../../shared/emailStates';
import { useLimitText } from '../../shared/useLimitText';

/** Says what happened to the last link, for whoever may have to send another one. */
function useResetState() {
  const { t } = useTranslation();
  return ({ state, emailState = 'NOT_SENT' }: Person, own: boolean) => {
    if (emailState === 'NO_MAILBOX' || emailState === 'COMPLAINT') {
      return t(`reset.${own ? 'why' : 'whyCall'}.${emailState}`);
    }
    if (state === 'RESET_EXPIRED' && emailState === 'NOT_TRIED') {
      return t('reset.why.NOT_TRIED_EXPIRED');
    }
    // Only these need something else than another link, or tell more than its age.
    const isFinal = ['RETURNED', 'FAILED'].includes(emailState);
    return t(`reset.why.${state === 'RESET_EXPIRED' && !isFinal ? 'EXPIRED' : emailState}`);
  };
}

export function ResetState({ person, own }: { person: Person; own: boolean }) {
  return <p>{useResetState()(person, own)}</p>;
}

/** Says what came of a reset, and only what the answer says. */
export function useResetDone() {
  const { t } = useTranslation();
  const stateOf = useResetState();
  return (person: Person, own: boolean) => {
    const about = { name: person.name ?? person.email, email: person.email };
    if (!isReset(person)) {
      return t('reset.done.set-up-already', about);
    }
    return person.state === 'RESET' && person.emailState === 'NOT_SENT'
      ? t('reset.done.reset', about)
      : `${t('reset.done.reset-already', about)} ${stateOf(person, own)}`;
  };
}

interface ResetFormProps {
  place: Place;
  person: Person;
  /** With the person as the server returned it. */
  onDone: (person: Person) => void;
  /** Shows what must happen first. Without it, the reason is only said here. */
  onCallNeeded?: (reason: 'call-needed' | 'number-not-checked') => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** The question before somebody is reset, or gets another link. */
export function ResetForm(props: ResetFormProps) {
  const { place, person, onDone, onCallNeeded, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('reset.limit');
  const [reason, setReason] = useState<ResetProblem | ResetLimit | 'problem'>();
  const [busy, setBusy] = useState(false);
  const again = isReset(person);

  async function send() {
    setBusy(true);
    setReason(undefined);
    const result = await resetPerson(place, person).catch(() => 'problem' as const);
    if (typeof result === 'object' && 'person' in result) {
      onDone(result.person);
      return;
    }
    setBusy(false);
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (onCallNeeded && (result === 'call-needed' || result === 'number-not-checked')) {
      onCallNeeded(result);
      return;
    }
    setReason(result);
  }

  const texts = {
    'address-hopeless': t(place.own ? 'reset.address-hopeless' : 'reset.address-hopelessCall'),
    'not-allowed': t(place.own ? 'reset.not-allowed' : 'reset.not-allowedCall'),
  };
  const text =
    typeof reason === 'object'
      ? limitText(reason)
      : reason === 'address-hopeless' || reason === 'not-allowed'
        ? texts[reason]
        : reason && t(`reset.${reason}`);
  // Nothing that is sent to this address helps.
  const hopeless = reason === 'address-hopeless' || (again && isHopeless(person.emailState));
  return (
    <>
      <p className="font-semibold wrap-anywhere">{person.name ?? person.email}</p>
      <p className="text-soft wrap-anywhere">{person.email}</p>
      {again && <ResetState person={person} own={place.own} />}
      {!hopeless && <p>{t(again ? 'reset.helpAgain' : 'reset.help')}</p>}
      {!again && person.resetNeedsCall && <p>{t('reset.helpInvitations')}</p>}
      <Problem takesFocus text={text} />
      {!hopeless && (
        <MainButton
          label={t(busy ? 'reset.sending' : again ? 'reset.sendAgain' : 'reset.submit')}
          busy={busy}
          onClick={() => void send()}
        />
      )}
      <TextButton label={t('invite.toList')} busy={busy} onClick={onBack} />
    </>
  );
}
