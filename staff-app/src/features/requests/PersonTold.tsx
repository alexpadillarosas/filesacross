import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';

interface PersonToldProps {
  /** What the server says would happen now. The release before doesn't say it. */
  told: OpenedRequest['arrival'];
  about: 'ARRIVED' | 'PROBLEM' | 'WITHDRAWN';
}

/**
 * How the Patient, or whoever signed, hears of what somebody is about to do. It names nobody, so it
 * can also stand where names are hidden.
 */
export function PersonTold({ told, about }: PersonToldProps) {
  const { t, i18n } = useTranslation();
  if (!told || !i18n.exists(`personTold.reader.${told.reader}`)) {
    return null;
  }
  const reader = t(`personTold.reader.${told.reader}`);
  switch (told.telling) {
    case 'EMAIL':
      return <p>{t(`personTold.email.${about}`, { reader })}</p>;
    case 'CALL':
      return <p>{t('personTold.CALL', { reader })}</p>;
    case 'TOLD_BEFORE':
      // Everybody who asks for it again hears that it was withdrawn.
      return about === 'WITHDRAWN' ? null : <p>{t(`personTold.before.${about}`, { reader })}</p>;
    case 'NOBODY':
      return <p>{t('personTold.NOBODY', { reader })}</p>;
    default:
      return null;
  }
}
