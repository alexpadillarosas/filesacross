import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { createPractice, type NamedPractice, type WrongDetail } from '../../api/practices';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';

interface NewPracticeFormProps {
  onCreated: (name: string) => void;
  /** This form created a practice before, although its answer never came. */
  onCreatedEarlier: (name: string) => void;
  onSessionChanged: () => void;
  onBack: () => void;
}

/** A name and an ABN. The server decides whether they can be used. */
export function NewPracticeForm(props: NewPracticeFormProps) {
  const { onCreated, onCreatedEarlier, onSessionChanged, onBack } = props;
  const { t, i18n } = useTranslation();
  const [form] = useState(() => crypto.randomUUID());
  const [name, setName] = useState('');
  const [abn, setAbn] = useState('');
  const [wrong, setWrong] = useState<WrongDetail>();
  const [problem, setProblem] = useState(false);
  /** The practices with this ABN, once the person was told. */
  const [sharedWith, setSharedWith] = useState<NamedPractice[]>();
  const [busy, setBusy] = useState(false);

  async function send() {
    setBusy(true);
    setWrong(undefined);
    setProblem(false);
    const answer = await createPractice({
      form,
      name,
      abn,
      sharesAbnWith: (sharedWith ?? []).map(({ id }) => id),
    }).catch(() => ({ result: 'problem' as const }));
    switch (answer.result) {
      case 'created':
        onCreated(answer.name);
        return;
      case 'form-used':
        onCreatedEarlier(answer.practices.map((one) => one.name).join(', '));
        return;
      case 'session-changed':
        onSessionChanged();
        return;
      case 'wrong':
        setWrong(answer.reason);
        break;
      case 'abn-in-use':
        setSharedWith(answer.practices);
        break;
      case 'problem':
        setProblem(true);
    }
    setBusy(false);
  }

  const reasons = {
    'name-missing': t('newPractice.name-missing'),
    'name-too-long': t('newPractice.name-too-long'),
    'abn-not-11-digits': t('newPractice.abn-not-11-digits'),
    'abn-wrong': t('newPractice.abn-wrong'),
  };
  const aboutName = wrong === 'name-missing' || wrong === 'name-too-long';
  const names = new Intl.ListFormat(i18n.language).format(
    (sharedWith ?? []).map((one) => one.name),
  );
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
      <Field
        kind="text"
        label={t('newPractice.name')}
        autoComplete="off"
        value={name}
        onChange={setName}
        problem={wrong && aboutName ? reasons[wrong] : undefined}
      />
      <Field
        kind="number"
        label={t('newPractice.abn')}
        help={t('newPractice.abnHelp')}
        autoComplete="off"
        value={abn}
        onChange={(typed) => {
          setAbn(typed);
          // The warning was about another number.
          setSharedWith(undefined);
        }}
        problem={wrong && !aboutName ? reasons[wrong] : undefined}
      />
      {/* It takes the focus, so that pressing Enter twice doesn't agree by mistake. */}
      <Problem
        takesFocus
        text={
          problem
            ? t('newPractice.problem')
            : sharedWith && t('newPractice.abnInUse', { names, count: sharedWith.length })
        }
      />
      <MainButton
        label={t(
          busy ? 'newPractice.sending' : sharedWith ? 'newPractice.share' : 'newPractice.submit',
        )}
        busy={busy}
      />
      {/* Not while something is being sent, so that its answer still finds this form. */}
      <TextButton label={t('newPractice.toList')} busy={busy} onClick={onBack} />
    </form>
  );
}
