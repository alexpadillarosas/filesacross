import { useTranslation } from 'react-i18next';
import { groupPhone } from '../../shared/phone';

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

/**
 * Whose number it is when nobody has signed.
 *
 * It needs no name of the Patient, because names can be hidden.
 */
export function useExpectedText() {
  const { t } = useTranslation();
  return (phone: string | undefined, patient: string | undefined): string => {
    if (!phone) {
      return t('needsYou.expectedNoNumber');
    }
    return patient ? t('needsYou.expectedSigner', { patient }) : t('needsYou.expectedHidden');
  };
}

interface Number {
  phone?: string | undefined;
  signer?: boolean | undefined;
  /** Of whoever to phone. Missing when somebody signed and nobody knows who. */
  name?: string | undefined;
}

/** The number of a Patient or Signer, or where to look for it. */
export function useNumberText() {
  const { t } = useTranslation();
  return ({ phone, signer, name }: Number): string => {
    if (phone) {
      return groupPhone(phone);
    }
    return t(signer && !name ? 'needsYou.unknownSigner' : 'needsYou.noNumber');
  };
}
