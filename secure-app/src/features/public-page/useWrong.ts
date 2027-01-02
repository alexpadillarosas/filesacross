import { useTranslation } from 'react-i18next';
import type { WrongField, WrongInForm } from '../../api/publicForms';

/** What stands beside a field that must be corrected. */
export function useWrong(wrong: readonly WrongInForm[]) {
  const { t } = useTranslation();
  const text = ({ field, fault }: WrongInForm): string => {
    switch (fault) {
      case 'MISSING':
        switch (field) {
          case 'PREVIOUS_NAME':
          case 'PHONE':
          case 'SIGNER_PHONE':
          case 'OLD_PRACTICE':
            return t('form.wrong.other');
          default:
            return t(`form.wrong.missing.${field}`);
        }
      case 'TOO_LONG':
      case 'LIKE_NUMBER':
      case 'OTHER_SIGNS':
      case 'LIKE_ADDRESS':
      case 'LIKE_SENTENCE':
        return field === 'AUTHORITY_WORDS'
          ? t(`form.wrong.words.${fault}`)
          : t(`form.wrong.name.${fault}`);
      case 'IN_FUTURE':
        return t('form.wrong.date.IN_FUTURE');
      case 'TWICE':
        return t('form.wrong.twice');
      case 'TOO_MANY':
        return t('form.wrong.tooMany');
      case 'WRONG':
        switch (field) {
          case 'DATE_OF_BIRTH':
            return t('form.wrong.date.WRONG');
          case 'EMAIL':
          case 'SIGNER_EMAIL':
            return t('form.wrong.email');
          case 'PHONE':
          case 'SIGNER_PHONE':
            return t('form.wrong.phone');
          default:
            return t('form.wrong.other');
        }
    }
  };
  /** @param place of the Old Practice that is meant */
  return (field: WrongField, place?: number): string | undefined => {
    const found = wrong.find((one) => one.field === field && one.place === place);
    return found && text(found);
  };
}
