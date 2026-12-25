import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  changeAppointment,
  findRequests,
  type SigningPack,
  type WrongRequest,
} from '../../api/requests';
import { writtenDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';

interface AppointmentFormProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  pack: SigningPack;
  /** Not saved when somebody else was first. */
  onChanged: (now: SigningPack, isSaved: boolean) => void;
  onSessionChanged: () => void;
}

/** The appointment stands on no form, so it can change after the signature too. */
export function AppointmentForm(props: AppointmentFormProps) {
  const { practice, email, pack, onChanged, onSessionChanged } = props;
  const { t } = useTranslation();
  const [typed, setTyped] = useState(writtenDate(pack.appointment ?? ''));
  const [wrong, setWrong] = useState<WrongRequest>();
  const [problem, setProblem] = useState<string>();
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);

  async function save() {
    setBusy(true);
    setWrong(undefined);
    setProblem(undefined);
    setSaved(false);
    const answer = await changeAppointment(practice, pack, email, typed).catch(() => undefined);
    if (answer?.result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (answer?.result === 'done') {
      setSaved(true);
      onChanged(answer.now, true);
    } else if (answer?.result === 'wrong') {
      setWrong(answer.wrong[0]);
    } else if (answer?.result === 'refused' && answer.reason.startsWith('pack-')) {
      await showChanges();
    } else {
      setProblem(t(`request.${answer?.result === 'refused' ? answer.reason : 'problem'}`));
    }
    setBusy(false);
  }

  /** Somebody else saved first. What was typed stays, and what is saved is shown. */
  async function showChanges() {
    const now = await findRequests(practice, pack.id, AbortSignal.timeout(20_000)).catch(
      () => undefined,
    );
    if (now === 'session-changed') {
      onSessionChanged();
    } else if (typeof now === 'object') {
      const theirs = writtenDate(now.appointment ?? '') || t('settings.nothing');
      setProblem(t('request.appointmentChanged', { theirs }));
      onChanged(now, false);
    } else {
      setProblem(t('request.problem'));
    }
  }

  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void save();
        }
      }}
    >
      <Field
        kind="text"
        label={t('request.field.appointment')}
        help={t('request.appointmentHelp')}
        autoComplete="off"
        value={typed}
        readOnly={busy}
        onChange={(value) => {
          if (busy) {
            return;
          }
          setTyped(value);
          setSaved(false);
        }}
        problem={wrong && t(`request.wrong.${wrong}`, { most: 0 })}
      />
      <Problem takesFocus text={problem} />
      <News text={saved ? t('request.saved') : undefined} />
      <MainButton label={t(busy ? 'request.saving' : 'request.saveAppointment')} busy={busy} />
    </form>
  );
}
