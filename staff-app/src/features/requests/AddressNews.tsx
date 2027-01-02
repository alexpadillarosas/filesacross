import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { groupPhone } from '../../shared/phone';

/** What to know about each. */
const HELP = {
  PROPOSED: 'proposedHelp',
  REPLACED: 'replacedHelp',
  CONFIRMED_AGAIN: 'confirmedAgainHelp',
  STOPPED: 'stoppedHelp',
} as const;

/** What became of the address since it was sent. Never because of whom. */
export function AddressNews({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const news = request.sent?.addressNews;
  if (!news) {
    return null;
  }
  return (
    <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
      <p className="font-semibold">{t(`addressNews.${news}`)}</p>
      <p>{t(`addressNews.${HELP[news]}`, { phone: groupPhone(request.oldPractice.phone) })}</p>
    </div>
  );
}
