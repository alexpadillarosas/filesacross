import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  addOldPractice,
  type CheckedOldPractice,
  type OldPractice,
  type Refusal,
  type WrongEntry,
} from '../../api/directory';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { EntryDetails } from '../../shared/EntryDetails';
import { EntryList } from './EntryList';

interface SaveOldPracticeProps {
  practice: string;
  /** The same for all tries with this form. */
  form: string;
  typedBy: string;
  checked: CheckedOldPractice;
  onAdded: (entry: OldPractice) => void;
  /** One that was there before. */
  onChoose: (entry: OldPractice) => void;
  onCorrect: () => void;
  /** Nothing was saved, because these must be corrected. */
  onWrong: (wrong: WrongEntry[]) => void;
  onBack: () => void;
  onSessionChanged: () => void;
}

/** Exactly what will be saved, and the entries that look like it, because nobody can undo it. */
export function SaveOldPractice(props: SaveOldPracticeProps) {
  const { practice, form, typedBy, onAdded, onChoose, onCorrect } = props;
  const { onWrong, onBack, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('directory.limit');
  const [checked, setChecked] = useState(props.checked);
  const [earlier, setEarlier] = useState<OldPractice>();
  const [reason, setReason] = useState<
    Refusal | 'busy' | 'entry-similar' | 'form-used' | 'problem' | { nextAt: string }
  >();
  const [busy, setBusy] = useState(false);
  const { similar, more } = checked;

  async function save() {
    setBusy(true);
    setReason(undefined);
    const result = await addOldPractice(practice, { form, typedBy, checked }).catch(
      () => 'problem' as const,
    );
    if (result === 'session-changed') {
      onSessionChanged();
      return;
    }
    if (typeof result === 'object' && 'added' in result) {
      onAdded(result.added);
      return;
    }
    if (typeof result === 'object' && 'wrong' in result) {
      onWrong(result.wrong);
      return;
    }
    setBusy(false);
    if (typeof result === 'string' || 'nextAt' in result) {
      setReason(result);
    } else if ('similar' in result) {
      setChecked({ ...checked, similar: result.similar, more: result.more });
      setReason('entry-similar');
    } else {
      setEarlier(result.earlier);
      setReason('form-used');
    }
  }

  const text = typeof reason === 'object' ? limitText(reason) : reason && t(`directory.${reason}`);
  if (earlier) {
    return (
      <>
        <Problem takesFocus text={text} />
        <EntryList entries={[earlier]} text="use" onChoose={onChoose} />
        <TextButton label={t('directory.toSearch')} onClick={onBack} />
      </>
    );
  }
  return (
    <>
      <p>{t('directory.reviewHelp')}</p>
      <EntryDetails of={checked}>
        <Detail label={t('directory.field.email')}>
          {checked.email ?? t('directory.noEmail')}
        </Detail>
      </EntryDetails>
      <p>{t('directory.seenBy')}</p>
      <Problem takesFocus text={text} />
      {similar.length > 0 && (
        <section className="grid gap-3">
          <h2 className="font-bold">{t('directory.similar')}</h2>
          <p>{t('directory.similarHelp')}</p>
          <EntryList entries={similar} text="use" busy={busy} onChoose={onChoose} />
          {more && <p>{t('directory.similarMore', { count: similar.length })}</p>}
        </section>
      )}
      <MainButton
        label={t(
          busy
            ? 'directory.saving'
            : similar.length > 0
              ? 'directory.saveAnyway'
              : 'directory.save',
        )}
        busy={busy}
        onClick={() => void save()}
      />
      <TextButton label={t('directory.correct')} busy={busy} onClick={onCorrect} />
    </>
  );
}
