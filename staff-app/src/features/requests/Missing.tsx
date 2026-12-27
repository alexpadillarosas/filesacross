import { useTranslation } from 'react-i18next';
import type { MissingForSending } from '../../api/patientChecks';

/** The one place that says what keeps a signed Request from being sent. */
export function Missing({ missing }: { missing: MissingForSending[] }) {
  const { t } = useTranslation();
  if (missing.length === 0) {
    return null;
  }
  return (
    <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
      <p className="font-semibold">{t('missing.start')}</p>
      <ul className="list-disc pl-5">
        {missing.map((one) => (
          <li key={one}>{t(`missing.${one}`)}</li>
        ))}
      </ul>
    </div>
  );
}
