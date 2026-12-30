import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { groupPhone } from '../../shared/phone';

/** That somebody wants to replace the address, or that it was replaced. Never who wanted it. */
export function AddressNews({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const news = request.sent?.addressNews;
  if (!news) {
    return null;
  }
  return (
    <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
      <p className="font-semibold">{t(`addressNews.${news}`)}</p>
      <p>
        {t(news === 'PROPOSED' ? 'addressNews.proposedHelp' : 'addressNews.replacedHelp', {
          phone: groupPhone(request.oldPractice.phone),
        })}
      </p>
    </div>
  );
}
