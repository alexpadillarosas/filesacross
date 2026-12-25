import { useTranslation } from 'react-i18next';
import { useSystemStatus } from './useSystemStatus';

const COLOURS = {
  checking: 'bg-paper text-soft',
  running: 'bg-okbg text-ok',
  problem: 'bg-needbg text-need',
};

/** What everybody sees who comes without a code. It never says whether a form was open here. */
export function StatusPage() {
  const { t } = useTranslation();
  const status = useSystemStatus();
  return (
    <main className="grid min-h-dvh place-items-center bg-sea p-6 text-ink">
      <section className="grid w-full max-w-md gap-6 rounded-3xl border border-line bg-paper p-8 text-center">
        <h1 className="text-3xl font-bold">{t('product')}</h1>
        <p role="status" className={`rounded-xl px-4 py-3 font-semibold ${COLOURS[status]}`}>
          {t(`status.${status}`)}
        </p>
        <p>{t('status.help')}</p>
      </section>
    </main>
  );
}
