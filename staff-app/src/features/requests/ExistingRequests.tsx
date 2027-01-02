import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { ExistingRequest } from '../../api/requests';
import { useDateText } from '../../shared/useDateText';

interface ExistingRequestsProps {
  requests: ExistingRequest[];
  /** The IDs of those that a corrected form takes the place of, if this is one. */
  corrects: readonly string[];
}

/** Links to Requests that were there before. In another tab, so that nothing typed is lost. */
export function ExistingRequests(props: ExistingRequestsProps) {
  const { requests, corrects } = props;
  const { t } = useTranslation();
  const dateText = useDateText();
  return (
    <ul className="grid gap-3">
      {requests.map(({ id, reference, oldPractice, preparedAt }) => (
        <li key={id} className="rounded-xl border border-line px-4 py-3 wrap-anywhere">
          <Link
            to={`/requests/${id}`}
            target="_blank"
            rel="noopener"
            className="rounded text-act underline"
          >
            {t('request.existing', {
              reference,
              name: oldPractice.name,
              date: dateText(preparedAt),
            })}
          </Link>
          {corrects.includes(id) && <p className="text-sm">{t('correct.one')}</p>}
        </li>
      ))}
    </ul>
  );
}
