import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  changeRole,
  isReset,
  removePerson,
  type Person,
  type TeamProblem,
  type TeamRole,
} from '../../api/people';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { isHopeless } from '../../shared/emailStates';
import { ResetState } from './ResetForm';

interface PersonFormProps {
  practice: string;
  person: Person;
  /** Whether it is the Practice Admin who looks at it. */
  isYou: boolean;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** Sends one change, and says why it didn't work. */
function useChange(onSessionChanged: () => void) {
  const { t } = useTranslation();
  const [reason, setReason] = useState<TeamProblem | 'problem'>();
  const [busy, setBusy] = useState(false);
  async function send(change: () => ReturnType<typeof changeRole>, onDone: () => void) {
    setBusy(true);
    setReason(undefined);
    const result = await change().catch(() => 'problem' as const);
    if (result === 'done') {
      onDone();
      return;
    }
    setBusy(false);
    if (result === 'session-changed') {
      onSessionChanged();
    } else {
      setReason(result);
    }
  }
  return { busy, send, problem: reason && t(`team.${reason}`) };
}

/** Somebody of the own practice: give the other role, or go on to a question. */
export function PersonForm(
  props: PersonFormProps & {
    onChanged: (role: TeamRole) => void;
    /** Before the Practice Admin gives up the own role. */
    onStaff: () => void;
    /** Also to send another link. */
    onReset: () => void;
    onRemove: () => void;
    /** Whether the Super Admin acts in the practice, who can also reset a Practice Admin. */
    isHelping: boolean;
  },
) {
  const {
    practice,
    person,
    isYou,
    onChanged,
    onStaff,
    onReset,
    onRemove,
    isHelping,
    onSessionChanged,
    onBack,
  } = props;
  const { t } = useTranslation();
  const { busy, send, problem } = useChange(onSessionChanged);
  const other = person.role === 'STAFF' ? 'PRACTICE_ADMIN' : 'STAFF';
  // Whoever has the mailbox could set up the sign-in of a Practice Admin then.
  const mustWait = isReset(person) && other === 'PRACTICE_ADMIN';
  const change = () =>
    void send(
      () => changeRole(practice, person.id, other),
      () => {
        onChanged(other);
      },
    );
  return (
    <>
      <p className="font-semibold wrap-anywhere">{person.name ?? person.email}</p>
      <p className="text-soft wrap-anywhere">{person.email}</p>
      <p>{t(`team.now.${person.role === 'STAFF' ? 'STAFF' : 'PRACTICE_ADMIN'}`)}</p>
      {isReset(person) && <ResetState person={person} own />}
      <p>{t(isYou ? 'team.isYou' : mustWait ? 'team.afterReset' : `team.effect.${other}`)}</p>
      <Problem takesFocus text={problem} />
      {!mustWait && (
        <MainButton
          label={t(busy ? 'team.changing' : `team.make.${other}`)}
          busy={busy}
          onClick={isYou ? onStaff : change}
        />
      )}
      {person.resetNeedsCall && !isHelping
        ? !isYou && <p>{t(person.role === 'STAFF' ? 'reset.byUsStaff' : 'reset.byUs')}</p>
        : !isHopeless(person.emailState) && (
            <TextButton
              label={t(isReset(person) ? 'reset.open' : 'reset.start')}
              busy={busy}
              onClick={onReset}
            />
          )}
      <TextButton label={t('team.remove')} busy={busy} onClick={onRemove} />
      <TextButton label={t('invite.toList')} busy={busy} onClick={onBack} />
    </>
  );
}

interface QuestionProps {
  person: Person;
  help: string;
  button: string;
  working: string;
  change: () => ReturnType<typeof changeRole>;
  onDone: () => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

function Question(props: QuestionProps) {
  const { person, help, button, working, change, onDone, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  const { busy, send, problem } = useChange(onSessionChanged);
  return (
    <>
      <p className="font-semibold wrap-anywhere">{person.name ?? person.email}</p>
      <p className="text-soft wrap-anywhere">{person.email}</p>
      <p>{help}</p>
      <Problem takesFocus text={problem} />
      <MainButton
        label={busy ? working : button}
        busy={busy}
        onClick={() => void send(change, onDone)}
      />
      <TextButton label={t('team.keep')} busy={busy} onClick={onBack} />
    </>
  );
}

/** The question before a Practice Admin gives up the own role. */
export function StaffForm(props: PersonFormProps & { onChanged: () => void }) {
  const { practice, person, onChanged, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  return (
    <Question
      {...{ person, onSessionChanged, onBack }}
      help={t('team.staffHelpYou')}
      button={t('team.staffYou')}
      working={t('team.changing')}
      change={() => changeRole(practice, person.id, 'STAFF')}
      onDone={onChanged}
    />
  );
}

/** The question before somebody is removed. */
export function RemoveForm(props: PersonFormProps & { onRemoved: () => void }) {
  const { practice, person, isYou, onRemoved, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  return (
    <Question
      {...{ person, onSessionChanged, onBack }}
      help={t(isYou ? 'team.removeHelpYou' : 'team.removeHelp')}
      button={t(isYou ? 'team.removeYou' : 'team.removeNow')}
      working={t('team.removing')}
      change={() => removePerson(practice, person.id)}
      onDone={onRemoved}
    />
  );
}
