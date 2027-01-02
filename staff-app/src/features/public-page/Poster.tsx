import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findPublicPage, type PublicPage } from '../../api/publicPage';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { QrCode } from '../../shared/QrCode';

interface PosterProps {
  practice: string;
  onSessionChanged: () => void;
}

/** Longer names are written smaller, so that everything stays on one page. */
const LONG = 60;

/** One A4 page for the wall, with what visitors see and the newest address. */
export function Poster({ practice, onSessionChanged }: PosterProps) {
  const { t } = useTranslation();
  const [page, setPage] = useState<PublicPage>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findPublicPage(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === undefined) {
        setFailed(true);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setPage(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (!page) {
    return (
      <>
        <p aria-live="polite">{!failed && t('publicPage.loading')}</p>
        <Problem text={failed ? t('publicPage.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('settings.again')}
            onClick={() => {
              setFailed(false);
              setTries(tries + 1);
            }}
          />
        )}
      </>
    );
  }
  const { checked } = page;
  const [newest] = page.addresses;
  if (!page.available || !page.on || !newest || !checked?.phone) {
    return <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('publicPage.noPoster')}</p>;
  }
  return (
    <>
      <div className="grid gap-4 print:hidden">
        <p>{t('publicPage.posterHelp')}</p>
        {page.stopped && (
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">
            {t(`publicPage.stopped.${page.stopped}`)}
          </p>
        )}
        <MainButton
          label={t('publicPage.print')}
          onClick={() => {
            window.print();
          }}
        />
      </div>
      <article
        aria-label={t('publicPage.poster')}
        className="grid justify-items-center gap-6 rounded-2xl border border-line bg-codebg p-6 text-center wrap-anywhere text-code print:rounded-none print:border-0 print:p-0"
      >
        <p
          className={`font-bold ${checked.name.length > LONG ? 'text-xl print:text-3xl' : 'text-3xl print:text-5xl'}`}
        >
          {checked.name}
        </p>
        <p className="text-xl font-semibold print:text-3xl">{t('publicPage.posterAsk')}</p>
        <QrCode
          text={newest.link}
          label={t('publicPage.posterCode')}
          size="w-full max-w-[9cm] print:w-[9cm]"
        />
        <p className="print:text-xl">{t('publicPage.posterScan')}</p>
        <p className="text-lg font-bold print:text-2xl">{page.start + newest.address}</p>
        <p className="print:text-xl">
          {t('publicPage.posterPhone', { phone: groupPhone(checked.phone) })}
        </p>
      </article>
    </>
  );
}
