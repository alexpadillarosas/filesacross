import { useTranslation } from 'react-i18next';
import type { Standing } from '../api/practiceChecks';

/** Why a practice that was checked can't send any more, for its own people. */
export function Stopped({ check }: { check: Standing }) {
  const { t, i18n } = useTranslation();
  if (!check.stopped) {
    return null;
  }
  const list = new Intl.ListFormat(i18n.language).format(
    check.changed.map((part) => t(`stopped.part.${part}`)),
  );
  return (
    <p className="rounded-xl bg-needbg px-4 py-3 text-need">
      {list
        ? t('stopped.changed', { count: check.changed.length, list })
        : t('stopped.changedBack')}
    </p>
  );
}
