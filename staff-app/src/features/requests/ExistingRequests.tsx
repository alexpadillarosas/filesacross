import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { ExistingRequest } from '../../api/requests';
import { useDateText } from '../../shared/useDateText';

/** Links to Requests that were there before. In another tab, so that nothing typed is lost. */
export function ExistingRequests({ requests }: { requests: ExistingRequest[] }) {
  const { t } = useTranslation();
  const dateText = useDateText();
  return (
    <ul className="grid gap-3">
      {requests.map(({ id, pack, reference, oldPractice, preparedAt }) => (
        <li key={id} className="rounded-xl border border-line px-4 py-3 wrap-anywhere">
          <Link
            to={`/prepare/${pack}`}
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
        </li>
      ))}
    </ul>
  );
}
