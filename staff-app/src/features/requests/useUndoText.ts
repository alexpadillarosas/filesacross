import { useTranslation } from 'react-i18next';
import type { RequestStop } from '../../api/requestStops';
import { longDate } from '../../shared/dates';

/** Whether a Request can be opened again once it is closed. The server said what it then allows. */
export function useUndoText() {
  const { t, i18n } = useTranslation();
  return (reopening: RequestStop['reopening'], hadLink: boolean) => {
    switch (reopening.to) {
      case 'WAITING_FOR_SIGNATURE':
        return t(reopening.othersWait ? 'stop.undoUnsignedOthers' : 'stop.undoUnsigned');
      case 'READY_TO_SEND':
      case 'NEW_FROM_WEBSITE': {
        const day = longDate(reopening.day ?? '', i18n.language);
        return t(hadLink ? 'stop.undoSent' : 'stop.undoSigned', { day });
      }
    }
    switch (reopening.why) {
      case 'SIGNATURE_TOO_OLD':
        return t('stop.undoTooOld');
      case 'NEWER_REQUEST':
        return t('stop.undoNewer', { reference: reopening.otherReference });
    }
    return t('stop.noUndoSigned');
  };
}
