import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { Contact } from '../../shared/Contact';
import { LINK } from '../../shared/link';
import { SignOut } from './SignOut';

/** All that the people of a suspended practice see: never why, since when or what is open. */
export function Suspended({ onSignedOut }: { onSignedOut: () => void }) {
  const { t } = useTranslation();
  return (
    <>
      <p>{t('suspended.help')}</p>
      <p>{t('suspended.kept')}</p>
      <p className="font-semibold">
        <Contact />
      </p>
      <Link to="/security" className={LINK}>
        {t('home.security')}
      </Link>
      <SignOut onSignedOut={onSignedOut} />
    </>
  );
}
