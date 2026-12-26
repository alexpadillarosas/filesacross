import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  changeAppointment,
  findRequests,
  type OpenedBy,
  type SigningPack,
  type WrongRequest,
} from '../../api/requests';
import { writtenDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { openedPage } from '../../shared/openedPage';
import { Problem } from '../../shared/Problem';
import { useLimitText } from '../../shared/useLimitText';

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
  const limitText = useLimitText('requests.limit');
  const [page] = useState<OpenedBy>(() => ({ page: openedPage(pack.id), openedBy: email }));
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
    const answer = await changeAppointment(practice, pack, page, typed).catch(() => undefined);
    if (answer?.result === 'session-changed') {
      setProblem(t('request.problem'));
      onSessionChanged();
    } else if (answer?.result === 'opening-limit') {
      setProblem(limitText(answer));
    } else if (answer?.result === 'done') {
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
    const signal = AbortSignal.timeout(20_000);
    const found = await findRequests(practice, pack.id, page, signal).catch(() => undefined);
    if (found?.result === 'done') {
      const theirs = writtenDate(found.shown.appointment ?? '') || t('settings.nothing');
      setProblem(t('request.appointmentChanged', { theirs }));
      onChanged(found.shown, false);
      return;
    }
    setProblem(found?.result === 'limit' ? limitText(found) : t('request.problem'));
    if (found?.result === 'session-changed') {
      onSessionChanged();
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
