import { MODES, type Mode } from '@filesacross/ui-tokens/modes';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { Radio } from '../../shared/Radio';

interface ModeChoiceProps {
  mode: Mode | undefined;
  onChoose: (mode: Mode) => void;
}

/** Light, dark, or as the computer has it. A press counts at once, without another button. */
export function ModeChoice({ mode, onChoose }: ModeChoiceProps) {
  const { t } = useTranslation();
  const id = useId();
  return (
    <>
      <p>{t('appearance.help')}</p>
      <fieldset className="grid gap-3">
        <legend className="pb-3 font-bold">{t('appearance.choose')}</legend>
        {MODES.map((one) => (
          <Radio
            key={one}
            group={id}
            label={t(`appearance.mode.${one}`)}
            help={one === 'system' ? t('appearance.systemHelp') : undefined}
            checked={mode === one}
            onChoose={() => {
              onChoose(one);
            }}
          />
        ))}
      </fieldset>
    </>
  );
}
