import { MODES, type Mode } from '@filesacross/ui-tokens/modes';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';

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
          <div key={one} className="grid grid-cols-[auto_1fr] items-start gap-x-3 gap-y-1">
            <input
              id={`${id}-${one}`}
              type="radio"
              name={id}
              checked={mode === one}
              aria-describedby={one === 'system' ? `${id}-help` : undefined}
              onChange={() => {
                onChoose(one);
              }}
              className="mt-0.5 size-6 accent-act"
            />
            <label htmlFor={`${id}-${one}`} className="font-semibold">
              {t(`appearance.mode.${one}`)}
            </label>
            {one === 'system' && (
              <p id={`${id}-help`} className="col-start-2 text-sm text-soft">
                {t('appearance.systemHelp')}
              </p>
            )}
          </div>
        ))}
      </fieldset>
    </>
  );
}
