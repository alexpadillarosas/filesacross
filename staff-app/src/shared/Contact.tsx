import { useTranslation } from 'react-i18next';

/** Whom to contact. The only place that says so, for when there is an address. */
export function Contact() {
  const { t } = useTranslation();
  return <>{t('contact')}</>;
}
