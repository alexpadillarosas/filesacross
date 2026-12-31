import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { LookAlike } from '../../api/waitingEntries';
import { LINK } from '../../shared/link';
import { TextButton } from '../../shared/TextButton';
import { OtherEntry } from './OtherEntry';

interface LookAlikesProps {
  entries: LookAlike[];
  onChoose: (one: LookAlike) => void;
}

/** Other entries, and what each has in common with the one that waits. */
export function LookAlikes({ entries, onChoose }: LookAlikesProps) {
  const { t } = useTranslation();
  return (
    <ul className="grid gap-3">
      {entries.map((one) => {
        const { oldPractice, samePhone, similarName, waiting } = one;
        const { id, name, suburb, state, rejected } = oldPractice;
        const place = t('directory.place', { name, suburb, state });
        return (
          <li key={id} className="grid gap-3 rounded-xl border border-line px-4 py-3">
            {(samePhone || similarName) && (
              <p className="font-semibold">
                {t(
                  samePhone
                    ? similarName
                      ? 'duplicates.alike.both'
                      : 'duplicates.alike.phone'
                    : 'duplicates.alike.name',
                )}
              </p>
            )}
            <OtherEntry of={one} />
            {rejected ? (
              <p>{t('duplicates.rejectedBefore')}</p>
            ) : waiting ? (
              <>
                <p>{t('duplicates.waitsToo')}</p>
                <Link to={`/duplicates/${id}`} className={LINK}>
                  {t('duplicates.toOther', { place })}
                </Link>
              </>
            ) : (
              <TextButton
                label={t('duplicates.same', { place })}
                onClick={() => {
                  onChoose(one);
                }}
              />
            )}
          </li>
        );
      })}
    </ul>
  );
}
