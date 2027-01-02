import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';

type Reasons = NonNullable<OpenedRequest['notAccepted']>['reasons'];

/** Such as "1 with a virus and 2 with a password". Never a code that this page doesn't know. */
export function useRefusedText() {
  const { t, i18n } = useTranslation();
  return (reasons: Reasons) =>
    new Intl.ListFormat(i18n.language).format(
      reasons.map(({ why, count }) =>
        why && i18n.exists(`files.why.${why}`, { count })
          ? t(`files.why.${why}`, { count })
          : t('files.why.OTHER', { count }),
      ),
    );
}
