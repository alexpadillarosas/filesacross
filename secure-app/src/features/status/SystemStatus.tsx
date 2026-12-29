import { useTranslation } from 'react-i18next';
import { useSystemStatus } from './useSystemStatus';

const COLOURS = {
  checking: 'bg-paper text-soft',
  running: 'bg-okbg text-ok',
  problem: 'bg-needbg text-need',
};

/** For everybody who comes without a code or a link. It never says whether a form was open here. */
export function SystemStatus() {
  const { t } = useTranslation();
  const status = useSystemStatus();
  return (
    <>
      <p>{t('status.help')}</p>
      <p role="status" className={`rounded-xl px-4 py-3 font-semibold ${COLOURS[status]}`}>
        {t(`status.${status}`)}
      </p>
    </>
  );
}
