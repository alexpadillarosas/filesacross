import { useTranslation } from 'react-i18next';
import type { SupportRequest } from '../../api/support';

/** Never a code, also when the server knows something that this page doesn't know yet. */
export function useSupportText() {
  const { t, i18n } = useTranslation();
  return {
    status: (status: SupportRequest['status']) =>
      status && i18n.exists(`request.status.${status}`)
        ? t(`request.status.${status}`)
        : t('request.unknownStatus'),
  };
}
