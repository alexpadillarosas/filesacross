import { LAVENDER, LOOKS, type Look, type Palette } from '@filesacross/ui-tokens/palettes';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import type { PaletteChoice as Choice } from '../../api/palette';
import { PalettePicture } from '../../shared/PalettePicture';
import { Radio } from '../../shared/Radio';

interface PaletteChoiceProps {
  choice: Choice | undefined;
  /** What the person sees without an own choice. */
  start: Palette | undefined;
  /** The Super Admin has none. */
  hasPractice: boolean;
  onChoose: (choice: Choice) => void;
}

const HEADINGS = Object.keys(LOOKS) as Look[];

/** The nine palettes under two headings, after the choice to have none of one's own. */
export function PaletteChoice(props: PaletteChoiceProps) {
  const { choice, start = LAVENDER, hasPractice, onChoose } = props;
  const { t } = useTranslation();
  const id = useId();
  const now = { palette: t(`appearance.palette.name.${start}`) };
  return (
    <fieldset aria-describedby={`${id}-help`} className="grid gap-4">
      <legend className="pb-1 font-bold">{t('appearance.palette.choose')}</legend>
      <p id={`${id}-help`} className="text-sm text-soft">
        {t('appearance.palette.help')}
      </p>
      <Radio
        group={id}
        label={t(hasPractice ? 'appearance.palette.practice' : 'appearance.palette.usual')}
        help={t(
          hasPractice ? 'appearance.palette.practiceHelp' : 'appearance.palette.usualHelp',
          now,
        )}
        picture={<PalettePicture palette={start} />}
        checked={choice === 'practice'}
        onChoose={() => {
          onChoose('practice');
        }}
      />
      {HEADINGS.map((look) => (
        <fieldset key={look} className="grid gap-3">
          <legend className="pb-2 text-sm font-semibold text-soft">
            {t(`appearance.palette.look.${look}`)}
          </legend>
          {LOOKS[look].map((palette) => (
            <Radio
              key={palette}
              group={id}
              label={t(`appearance.palette.name.${palette}`)}
              picture={<PalettePicture palette={palette} />}
              checked={choice === palette}
              onChoose={() => {
                onChoose(palette);
              }}
            />
          ))}
        </fieldset>
      ))}
    </fieldset>
  );
}
