import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { useSystemStatus } from './useSystemStatus';

const COLOURS = {
  checking: 'bg-paper text-soft',
  running: 'bg-okbg text-ok',
  problem: 'bg-needbg text-need',
};

export function StatusPage() {
  const { t } = useTranslation();
  const status = useSystemStatus();
  return (
    <Page>
      <p role="status" className={`rounded-xl px-4 py-3 font-semibold ${COLOURS[status]}`}>
        {t(`status.${status}`)}
      </p>
    </Page>
  );
}
