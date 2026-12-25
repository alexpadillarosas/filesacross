import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  checkOldPractice,
  type CheckedOldPractice,
  type OldPracticeForm as Typed,
  type Refusal,
  type WrongEntry,
} from '../../api/directory';
import { Choice } from '../../shared/Choice';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { STATES } from '../../shared/states';
import { TextButton } from '../../shared/TextButton';

interface OldPracticeFormProps {
  practice: string;
  start: Typed;
  /** What the server refused when it was saved. */
  startsWrong?: WrongEntry[] | undefined;
  /** Nothing is wrong, and nothing is saved yet. */
  onChecked: (typed: Typed, checked: CheckedOldPractice) => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** The public details of a practice that isn't in the Directory. The server checks every field. */
export function OldPracticeForm(props: OldPracticeFormProps) {
  const { practice, start, startsWrong = [], onChecked, onSessionChanged, onBack } = props;
  const { t } = useTranslation();
  const [typed, setTyped] = useState(start);
  const [wrong, setWrong] = useState(startsWrong);
  const [reason, setReason] = useState<Refusal | 'checkFailed'>();
  const [busy, setBusy] = useState(false);
  const change = (part: Partial<Typed>) => {
    setTyped((before) => ({ ...before, ...part }));
  };

  async function send() {
    setBusy(true);
    setReason(undefined);
    setWrong([]);
    const result = await checkOldPractice(practice, typed).catch(() => 'checkFailed' as const);
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (typeof result === 'object' && 'similar' in result) {
      onChecked(typed, result);
      return;
    }
    setBusy(false);
    if (typeof result === 'object') {
      setWrong(result.wrong);
    } else {
      setReason(result);
    }
  }

  // Of all the wrong ones, the first on the page takes the focus.
  const problemOf = (...about: WrongEntry[]) => {
    const found = wrong.find((one) => about.includes(one));
    return {
      problem: found && t(`directory.wrong.${found}`),
      problemTakesFocus: found !== undefined && found === wrong[0],
    };
  };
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
      <p>{t('directory.addHelp')}</p>
      <Field
        kind="text"
        label={t('directory.field.name')}
        autoComplete="off"
        value={typed.name}
        onChange={(name) => {
          change({ name });
        }}
        {...problemOf('NAME_MISSING', 'NAME_TOO_LONG')}
      />
      <Field
        kind="text"
        label={t('directory.field.suburb')}
        autoComplete="off"
        value={typed.suburb}
        onChange={(suburb) => {
          change({ suburb });
        }}
        {...problemOf('SUBURB_MISSING', 'SUBURB_TOO_LONG')}
      />
      <Choice
        label={t('directory.field.state')}
        value={typed.state}
        none={t('directory.choose')}
        options={STATES.map((value) => ({ value, label: t(`settings.states.${value}`) }))}
        onChange={(state) => {
          change({ state });
        }}
        {...problemOf('STATE_MISSING')}
      />
      <Field
        kind="phone"
        label={t('directory.field.phone')}
        help={t('directory.phoneHelp')}
        autoComplete="off"
        value={typed.phone}
        onChange={(phone) => {
          change({ phone });
        }}
        {...problemOf('PHONE_WRONG')}
      />
      <Field
        kind="web"
        label={t('directory.field.listing')}
        help={t('directory.listingHelp')}
        autoComplete="off"
        value={typed.listing}
        onChange={(listing) => {
          change({ listing });
        }}
        {...problemOf('LISTING_WRONG')}
      />
      <Field
        label={t('directory.field.email')}
        help={t('directory.emailHelp')}
        autoComplete="off"
        value={typed.email}
        onChange={(email) => {
          change({ email });
        }}
        {...problemOf('EMAIL_WRONG')}
      />
      <Problem takesFocus text={reason && t(`directory.${reason}`)} />
      <MainButton label={t(busy ? 'directory.checking' : 'directory.check')} busy={busy} />
      <TextButton label={t('directory.toSearch')} busy={busy} onClick={onBack} />
    </form>
  );
}
