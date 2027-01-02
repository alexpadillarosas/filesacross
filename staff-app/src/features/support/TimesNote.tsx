import { useTranslation } from 'react-i18next';

/** The Super Admin belongs to no practice, so every time is in the time zone of this computer. */
export function TimesNote() {
  const { t } = useTranslation();
  const { timeZone } = Intl.DateTimeFormat().resolvedOptions();
  return <p className="text-sm text-soft">{t('support.times', { zone: timeZone })}</p>;
}
