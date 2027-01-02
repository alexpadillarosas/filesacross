import { useTranslation } from 'react-i18next';

interface Whom {
  signer?: boolean | undefined;
  /** Nobody has signed, and somebody else than the Patient was going to. */
  stillToSign?: boolean | undefined;
}

/** Whom to phone, without a name. */
export function useWhom() {
  const { t } = useTranslation();
  return ({ signer, stillToSign }: Whom): string =>
    t(
      stillToSign
        ? 'needsYou.phoneExpected'
        : signer
          ? 'needsYou.phoneSigner'
          : 'needsYou.phonePatient',
    );
}

/** Whose number it is when nobody has signed. */
export function useExpectedText() {
  const { t } = useTranslation();
  return (phone: string | undefined, patient: string | undefined): string =>
    phone ? t('needsYou.expectedSigner', { patient }) : t('needsYou.expectedNoNumber');
}
