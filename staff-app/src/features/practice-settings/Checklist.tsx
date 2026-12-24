import { useTranslation } from 'react-i18next';
import type { PracticeDetails } from '../../api/practiceDetails';

const PARTS = ['PHONE', 'SOFTWARE', 'STATE', 'TIME_ZONE', 'COLOUR', 'REPLY_INBOX'] as const;

/** What is saved, and what is still missing. */
export function Checklist({ missing }: Pick<PracticeDetails, 'missing'>) {
  const { t } = useTranslation();
  return (
    <section className="grid gap-2">
      <h2 className="font-bold">{t('settings.checklist')}</h2>
      <p className="text-sm">
        {missing.length > 0
          ? t('settings.missing', { count: missing.length })
          : t('settings.complete')}
      </p>
      <ul className="grid gap-1">
        {PARTS.map((part) => {
          const isMissing = missing.includes(part);
          return (
            <li key={part} className="flex items-baseline justify-between gap-4">
              <span>{t(`settings.part.${part}`)}</span>
              <span
                className={`rounded-lg px-2 py-1 text-sm font-semibold ${isMissing ? 'bg-needbg text-need' : 'bg-okbg text-ok'}`}
              >
                {t(isMissing ? 'settings.partMissing' : 'settings.partDone')}
              </span>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
