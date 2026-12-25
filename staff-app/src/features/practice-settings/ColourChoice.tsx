import {
  asColour,
  LAVENDER_COLOURS,
  OUR_COLOUR,
  practiceColours,
} from '@filesacross/ui-tokens/practiceColour';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { Field } from '../../shared/Field';

interface ColourChoiceProps {
  value: string;
  onChange: (colour: string) => void;
  problem: string | undefined;
  problemTakesFocus: boolean;
}

const MODES = ['light', 'dark'] as const;

/** Typed, or picked in the browser's own picker, with what becomes of it. */
export function ColourChoice(props: ColourChoiceProps) {
  const { value, onChange, problem, problemTakesFocus } = props;
  const { t } = useTranslation();
  const id = useId();
  const chosen = asColour(value);
  const colours = chosen && practiceColours(chosen);
  return (
    <div className="grid gap-3">
      <Field
        kind="colour"
        label={t('settings.colour')}
        help={t('settings.colourHelp')}
        autoComplete="off"
        value={value}
        onChange={onChange}
        problem={problem}
        problemTakesFocus={problemTakesFocus}
      />
      <div className="flex items-center gap-3">
        <input
          id={id}
          type="color"
          value={chosen ?? OUR_COLOUR}
          onChange={(event) => {
            onChange(event.target.value);
          }}
          className="h-11 w-16 cursor-pointer rounded-xl border border-soft bg-paper p-1"
        />
        <label htmlFor={id}>{t('settings.colourPick')}</label>
      </div>
      <figure className="grid gap-2">
        <figcaption className="text-sm text-soft">
          {t(colours ? 'settings.preview' : 'settings.previewOurs')}
        </figcaption>
        <div className="grid grid-cols-2 gap-3">
          {MODES.map((mode) => (
            <div
              key={mode}
              data-preview={mode}
              // Patients see it in Lavender, whatever palette this person has.
              style={{ ...LAVENDER_COLOURS, ...colours, colorScheme: mode }}
              className="grid content-start gap-2 rounded-xl border border-line bg-paper p-3 text-sm text-ink"
            >
              <p>{t(`settings.previewIn.${mode}`)}</p>
              <p className="text-act underline">{t('settings.previewText')}</p>
              <p className="rounded-xl bg-act px-3 py-2 text-center font-bold text-on">
                {t('settings.previewButton')}
              </p>
            </div>
          ))}
        </div>
      </figure>
    </div>
  );
}
