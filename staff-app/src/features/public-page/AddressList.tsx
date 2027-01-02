import { useTranslation } from 'react-i18next';
import type { PublicPage } from '../../api/publicPage';
import { useMomentText } from '../../shared/useMomentText';

/** All that lead to the page, with when and by whom. The newest first. */
export function AddressList({ addresses }: Pick<PublicPage, 'addresses'>) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  return (
    <ul className="grid gap-2">
      {addresses.map(({ address, addedAt, byPractice }) => (
        <li key={address} className="grid gap-1 border-t border-line pt-2 wrap-anywhere">
          <span className="font-semibold">{address}</span>
          <span className="text-sm text-soft">
            {t(byPractice ? 'publicPage.chosen' : 'publicPage.added', {
              moment: momentText(addedAt),
            })}
          </span>
        </li>
      ))}
    </ul>
  );
}
