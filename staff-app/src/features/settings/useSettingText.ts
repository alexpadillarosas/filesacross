import { useTranslation } from 'react-i18next';
import type { SettingNow } from '../../api/settings';
import { CHOICES } from './values';

/** The words for values of settings. */
export function useSettingText() {
  const { t, i18n } = useTranslation();
  const valueText = ({ setting, unit }: SettingNow, value: number): string => {
    if (unit === 'CHOICE') {
      const choice =
        setting === 'WHO_MAY_CONFIRM' ? CHOICES[setting].find((one) => one === value) : undefined;
      return choice ? t(`limits.choice.WHO_MAY_CONFIRM.${choice}`) : String(value);
    }
    return value === 0 ? t('limits.none') : t(`limits.unit.${unit}`, { count: value });
  };
  /** Such as "5 to 60 minutes". */
  const rangeText = (of: SettingNow, lowest = of.lowest, highest = of.highest): string =>
    lowest === highest
      ? valueText(of, lowest)
      : t('limits.rangeOf', {
          lowest: lowest.toLocaleString(i18n.language),
          highest: valueText(of, highest),
        });
  return { valueText, rangeText };
}
