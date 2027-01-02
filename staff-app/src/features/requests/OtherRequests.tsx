import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { RequestSending } from '../../api/sendings';
import { useDateText } from '../../shared/useDateText';

/** A warning before something goes out: the same Old Practice has another open Request for the Patient. */
export function OtherRequests({ others }: { others: RequestSending['others'] }) {
  const { t } = useTranslation();
  const dateText = useDateText();
  return (
    others.length > 0 && (
      <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
        <p>{t('sending.others')}</p>
        <ul className="grid gap-1">
          {others.map(({ id, reference, preparedAt }) => (
            <li key={id}>
              <Link
                to={`/requests/${id}`}
                target="_blank"
                rel="noopener"
                className="rounded underline"
              >
                {t('sending.other', { reference, date: dateText(preparedAt) })}
              </Link>
            </li>
          ))}
        </ul>
      </div>
    )
  );
}
