import { useTranslation } from 'react-i18next';
import type { WrongCheck } from '../../api/practiceChecks';

/** What to say at each field. Of all the wrong ones, the first on the page takes the focus. */
export function useProblems(wrong: WrongCheck[]) {
  const { t } = useTranslation();
  return (...about: WrongCheck[]) => {
    const found = wrong.find((one) => about.includes(one));
    return {
      problem: found && t(`checks.wrong.${found}`),
      problemTakesFocus: found !== undefined && found === wrong[0],
    };
  };
}
