import { useTranslation } from 'react-i18next';

interface Place {
  name: string;
  suburb: string;
  /** Only somebody typed an Old Practice without one, so it isn't in the Directory. */
  state?: string;
}

/** An Old Practice in one line, also one that a patient typed on the public page. */
export function usePlaceText() {
  const { t } = useTranslation();
  return ({ name, suburb, state }: Place) =>
    state ? t('directory.place', { name, suburb, state }) : t('directory.typed', { name, suburb });
}
