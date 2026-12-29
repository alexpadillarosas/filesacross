import { createContext, useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { Contact } from './Contact';

/** Whether FilesAcross has stopped new Requests for the practice of whoever is signed in. */
export const NewRequestsStopped = createContext(false);

/** What would prepare or send a new one isn't offered then. */
export const useNewRequestsStopped = () => useContext(NewRequestsStopped);

/** Why nobody can prepare one, before anybody tries, and what still goes on. */
export function NoNewRequests() {
  const { t } = useTranslation();
  if (!useNewRequestsStopped()) {
    return null;
  }
  return (
    <p className="rounded-xl bg-needbg px-4 py-3 text-need">
      {t('noNewRequests')} <Contact />
    </p>
  );
}
