import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenedRequest } from '../../api/requests';
import { LINK } from '../../shared/link';

/**
 * What FilesAcross decided about the entry of the Old Practice. Once the form is signed, the part
 * about sending says it, but only for a Request that is still at the entry that was merged. So the
 * other one of the two says it here.
 */
export function EntryNews({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { oldPractice, staying, twice, status, pack, frozen } = request;
  const link = (to: 'signing.correct' | 'missing.toBoth') => (
    <Link to={`/prepare/${pack}`} className={LINK}>
      {t(to)}
    </Link>
  );
  if (status !== 'WAITING_FOR_SIGNATURE') {
    return (
      twice &&
      !staying && (
        <>
          <News>
            {twice === 'COMPLETE'
              ? t('missing.completed', { staying: oldPractice.name })
              : t('request.entry.twiceSigned')}
          </News>
          {twice === 'OPEN' && link('missing.toBoth')}
        </>
      )
    );
  }
  if (!oldPractice.rejected && !staying && !twice) {
    return null;
  }
  return (
    <>
      <News>
        {oldPractice.rejected
          ? t(frozen ? 'request.entry.rejectedSigned' : 'request.entry.rejected')
          : twice
            ? staying
              ? t('missing.why.TWICE_IN_FORM', { old: oldPractice.name, staying: staying.name })
              : t(frozen ? 'request.entry.twiceSigned' : 'request.entry.twiceHere')
            : t('missing.why.MERGED', { staying: staying?.name })}
      </News>
      {oldPractice.rejected && <p>{t('missing.askSupport')}</p>}
      {!frozen && (oldPractice.rejected ?? twice) && link('signing.correct')}
      {frozen && !oldPractice.rejected && twice === 'OPEN' && link('missing.toBoth')}
    </>
  );
}

function News({ children }: { children: string }) {
  return <p className="rounded-xl bg-needbg px-4 py-3 text-need">{children}</p>;
}
