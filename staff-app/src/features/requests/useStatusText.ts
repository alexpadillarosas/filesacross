import { useTranslation } from 'react-i18next';
import type { ListedRequest } from '../../api/requests';

interface Shown {
  status?: ListedRequest['status'] | undefined;
  closedReason?: ListedRequest['closedReason'] | undefined;
}

/** The status, or why a Request was closed. In words also when only a later server knows it. */
export function useStatusText() {
  const { t, i18n } = useTranslation();
  return ({ status, closedReason }: Shown): string => {
    if (closedReason && i18n.exists(`request.closed.${closedReason}`)) {
      return t(`request.closed.${closedReason}`);
    }
    return status && i18n.exists(`request.status.${status}`)
      ? t(`request.status.${status}`)
      : t('request.unknownStatus');
  };
}
