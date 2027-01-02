import { useTranslation } from 'react-i18next';
import { Detail } from '../../shared/Detail';
import { differenceOf, warningsAbout } from './compare';

interface TwoAddressesProps {
  oldEmail: string;
  newEmail: string;
  /** Whether another Old Practice has the new one too. Only the Super Admin hears of that. */
  isShared?: boolean;
}

/** The old and the new address one above the other, to compare them letter by letter. */
export function TwoAddresses({ oldEmail, newEmail, isShared = false }: TwoAddressesProps) {
  const { t } = useTranslation();
  const [before, other, after] = differenceOf(oldEmail, newEmail);
  const lacksLetters = other === '';
  const warnings = [
    ...(lacksLetters ? (['lettersMissing'] as const) : []),
    ...warningsAbout(oldEmail, newEmail),
    ...(isShared ? (['sharedEmail'] as const) : []),
  ];
  return (
    <>
      <Detail label={t('change.oldEmail')}>
        <span className="font-mono text-lg">{oldEmail}</span>
      </Detail>
      <Detail label={t('change.newEmail')}>
        <span className="font-mono text-lg">
          {before}
          {lacksLetters ? (
            // Only a line at the place, so that nobody copies or hears a letter that isn't there.
            <strong className="border-l-4 border-need" data-place="missing" />
          ) : (
            <strong className="underline underline-offset-4">{other}</strong>
          )}
          {after}
        </span>
      </Detail>
      {warnings.length > 0 && (
        <Detail label={t('change.lookTwice')}>
          <ul className="list-disc rounded-xl bg-needbg py-2 pr-4 pl-8 text-need">
            {warnings.map((one) => (
              <li key={one}>{t(`change.warning.${one}`)}</li>
            ))}
          </ul>
        </Detail>
      )}
    </>
  );
}
