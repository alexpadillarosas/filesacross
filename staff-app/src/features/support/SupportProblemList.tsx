import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findSupportProblems } from '../../api/support';
import { LINK } from '../../shared/link';
import { useMomentText } from '../../shared/useMomentText';
import { Loading } from './Loading';
import { RequestLink } from './RequestLink';
import { TimesNote } from './TimesNote';
import { useFound } from './useFound';

/** The way to the list below, and how long it is. Without the number while nobody knows it. */
export function ProblemsLink({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t } = useTranslation();
  const { found } = useFound(findSupportProblems, onSessionChanged);
  return (
    <Link to="/support/problems" className={LINK}>
      {found
        ? t(found.more ? 'support.problemsLinkMore' : 'support.problemsLinkCount', {
            number: found.problems.length,
          })
        : t('support.problemsLink')}
    </Link>
  );
}

/** What is stuck by a fault of the system, in every practice. It names no Patient. */
export function SupportProblemList({ onSessionChanged }: { onSessionChanged: () => void }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const { found, hasFailed, again } = useFound(findSupportProblems, onSessionChanged);
  if (!found) {
    return <Loading hasFailed={hasFailed} onAgain={again} />;
  }
  const { problems, more } = found;
  return (
    <>
      <p>{t('support.problemsLead')}</p>
      <TimesNote />
      {problems.length === 0 ? (
        <p>{t('support.noProblems')}</p>
      ) : (
        <ul className="grid gap-3">
          {problems.map(({ request, reference, newPractice, oldPractice, problem, since }) => (
            <li
              key={`${request} ${problem ?? ''}`}
              className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere"
            >
              <RequestLink request={request} reference={reference} />
              <p className="font-semibold">
                {problem && i18n.exists(`support.problem.${problem}`)
                  ? t(`support.problem.${problem}`)
                  : t('support.otherProblem')}
              </p>
              <p className="text-sm text-soft">
                {t(
                  problem?.startsWith('EMAIL_') ? 'support.problemEmail' : 'support.problemSince',
                  {
                    moment: momentText(since),
                  },
                )}
              </p>
              <p className="text-sm">
                {t('support.newPractice')}: {newPractice}
              </p>
              <p className="text-sm">
                {t('support.oldPractice')}: {oldPractice ?? t('support.notChosen')}
              </p>
            </li>
          ))}
        </ul>
      )}
      {more && <p>{t('support.moreProblems', { count: problems.length })}</p>}
    </>
  );
}
