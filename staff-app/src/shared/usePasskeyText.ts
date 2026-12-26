import { useTranslation } from 'react-i18next';
import type { NoPasskey } from '../api/device';
import type { Refusal } from '../api/passkeys';

export type PasskeyReason = Refusal | NoPasskey | 'incomplete' | 'too-late' | 'problem';

/** Why something with a passkey didn't work, in words. */
export function usePasskeyText() {
  const { t } = useTranslation();
  return (reason: PasskeyReason) => {
    switch (reason) {
      case 'too-many-tries':
        return t('signIn.too-many-tries');
      // The page that asked goes elsewhere with these.
      case 'session-changed':
      case 'link-refused':
      case 'problem':
        return t('status.problem');
      default:
        return t(`passkeys.reason.${reason}`);
    }
  };
}
