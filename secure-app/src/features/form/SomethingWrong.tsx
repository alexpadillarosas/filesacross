import { useId, useState, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { FormProblem } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import type { Visit } from './visit';

const PROBLEMS: readonly FormProblem[] = [
  'NAME',
  'DATE_OF_BIRTH',
  'OLD_PRACTICE',
  'SOMETHING_ELSE',
];

interface SomethingWrongProps {
  visit: Visit;
  status: string | undefined;
  onSend: (problem: FormProblem) => void;
  onBack: () => void;
}

/** Asked first, because the form can't be opened again without Staff. */
export function SomethingWrong({ visit, status, onSend, onBack }: SomethingWrongProps) {
  const { t } = useTranslation();
  const id = useId();
  const [chosen, setChosen] = useState<FormProblem>();
  const [isMissing, setMissing] = useState(false);
  const { busy, problem, changes } = visit;
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    setMissing(!chosen);
    if (chosen) {
      onSend(chosen);
    }
  };
  return (
    <Page title={t('wrong.title')} status={status}>
      <Notice text={changes > 0 ? t('wrong.changed') : undefined} time={changes} takesFocus />
      <p id={`${id}-help`}>{t('wrong.help')}</p>
      <form onSubmit={send} noValidate className="grid gap-5">
        <fieldset aria-describedby={`${id}-help`} className="grid gap-2">
          <legend className="mb-2 font-semibold">{t('wrong.label')}</legend>
          {PROBLEMS.map((one) => (
            <label
              key={one}
              className="flex cursor-pointer items-center gap-3 rounded-xl border border-soft px-4 py-3"
            >
              <input
                type="radio"
                name={id}
                value={one}
                checked={chosen === one}
                // What is on its way can't change any more.
                disabled={busy && chosen !== one}
                onChange={() => {
                  setChosen(one);
                  setMissing(false);
                }}
                className="size-5 accent-act"
              />
              {t(`wrong.${one}`)}
            </label>
          ))}
        </fieldset>
        <Notice text={isMissing ? t('wrong.missing') : problem && t('wrong.notSent')} />
        <MainButton label={t(busy ? 'wrong.busy' : 'wrong.send')} busy={busy} />
      </form>
      <TextButton label={t('wrong.back')} busy={busy} onClick={onBack} />
    </Page>
  );
}
