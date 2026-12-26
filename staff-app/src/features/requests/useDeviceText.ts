import { useTranslation } from 'react-i18next';
import type { SigningDevice } from '../../api/signingForms';

/** The device in a sentence. Never a code, also when the server knows one that this page doesn't. */
export function useDeviceText() {
  const { t, i18n } = useTranslation();
  return (device: SigningDevice | null | undefined): string =>
    t(
      device && i18n.exists(`signing.device.${device}`)
        ? `signing.device.${device}`
        : 'signing.device.OTHER',
    );
}
