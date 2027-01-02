import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { useMomentText } from '../../shared/useMomentText';

/** What was deleted of one time that files came. Nobody could confirm those with a virus. */
export function useEndedText() {
  const { t } = useTranslation();
  const momentText = useMomentText();
  return ({ round, at, files, blocked }: OpenedRequest['ended'][number]): string => {
    const names = { count: files, round, moment: momentText(at) };
    if (blocked === files) {
      return t('files.endedBlocked', names);
    }
    const all = t('files.ended', names);
    return blocked > 0 ? `${all} ${t('files.blockedOfThem', { count: blocked })}` : all;
  };
}
