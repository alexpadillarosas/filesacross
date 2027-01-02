import { useTranslation } from 'react-i18next';
import type { SignedForm } from '../../api/signedForms';
import { useMomentText } from '../../shared/useMomentText';

/** Where the link went with which the form was signed, so that Staff can compare it. */
export function EmailedTo({ of }: { of: SignedForm['emailedTo'] }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  return (
    of && (
      <p className="wrap-anywhere">
        {t('emailForm.emailed', {
          address: of.address,
          name: of.by ?? t('emailForm.somebody'),
          moment: momentText(of.at),
        })}
      </p>
    )
  );
}
