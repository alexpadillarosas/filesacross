import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useParams } from 'react-router';
import {
  addPageAddress,
  findPageOfPractice,
  type PublicPage,
  type WrongAddress,
} from './api/publicPage';
import { AddressField } from './features/public-page/AddressField';
import { AddressList } from './features/public-page/AddressList';
import { ForGoodQuestion } from './features/public-page/ForGoodQuestion';
import { NotLoaded } from './features/public-page/NotLoaded';
import { Page } from './layout/Page';
import { LINK } from './shared/link';
import { MainButton } from './shared/MainButton';
import { News } from './shared/News';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { useLimitText } from './shared/useLimitText';

interface PublicPageOfPracticeProps {
  status: Status;
  onSessionChanged: () => void;
}

/** The public page of one practice, for the Super Admin, who adds addresses and does no more. */
export function PublicPageOfPractice(props: PublicPageOfPracticeProps) {
  const { t } = useTranslation();
  const { practice = '' } = useParams();
  return (
    <Page key="public-page" title={t('publicPage.ofTitle')} {...props.status}>
      {/* Nothing of one practice stays on the page of another. */}
      <PageOf key={practice} practice={practice} onSessionChanged={props.onSessionChanged} />
      <Link to="/practices" className={LINK}>
        {t('people.toPractices')}
      </Link>
    </Page>
  );
}

interface PageOfProps {
  practice: string;
  onSessionChanged: () => void;
}

function PageOf({ practice, onSessionChanged }: PageOfProps) {
  const { t } = useTranslation();
  const limitText = useLimitText('publicPage.limit');
  const [page, setPage] = useState<PublicPage>();
  const [missing, setMissing] = useState<'not-found' | 'load-failed'>();
  const [tries, setTries] = useState(0);
  const [address, setAddress] = useState('');
  const [wrong, setWrong] = useState<WrongAddress>();
  const [problem, setProblem] = useState<string>();
  const [news, setNews] = useState<string>();
  /** Before the address is taken for good. */
  const [isAsking, setAsking] = useState(false);
  /** The field is there again after the question. */
  const [isBack, setBack] = useState(false);
  const [busy, setBusy] = useState(false);
  /** Goes up with every answer to a press, so that an older look never hides it. */
  const presses = useRef(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const before = presses.current;
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findPageOfPractice(practice, signal).catch(() => 'load-failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (before !== presses.current) {
        // It can be older than what the press said, and newer than what the press began with.
        setTries((count) => count + 1);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else if (typeof answer === 'string') {
        setMissing(answer);
      } else {
        setMissing(undefined);
        setPage(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  async function add() {
    setBusy(true);
    setWrong(undefined);
    setProblem(undefined);
    setNews(undefined);
    const answer = await addPageAddress(practice, address).catch(() => undefined);
    presses.current++;
    setBusy(false);
    setAsking(false);
    setBack(true);
    switch (answer?.result) {
      case 'done':
        setPage(answer.now);
        setMissing(undefined);
        setNews(t('publicPage.addDone', { address: address.trim() }));
        setAddress('');
        break;
      case 'wrong':
        setWrong(answer);
        break;
      case 'limit':
        setProblem(limitText(answer));
        break;
      case 'refused':
        setProblem(t(`publicPage.refused.${answer.reason}`));
        setTries((before) => before + 1);
        break;
      case 'session-changed':
        onSessionChanged();
        break;
      case undefined:
        setProblem(t('settings.problem'));
    }
  }

  const lookAgain = () => {
    setMissing(undefined);
    setTries(tries + 1);
  };
  if (!page) {
    return (
      <>
        <p aria-live="polite">{!missing && t('publicPage.loading')}</p>
        <Problem text={missing === 'not-found' ? t('people.notFound') : undefined} />
        {missing === 'load-failed' && <NotLoaded isOlderShown={false} onAgain={lookAgain} />}
      </>
    );
  }
  const { addresses } = page;
  return (
    <>
      <h2 className="text-2xl font-bold wrap-anywhere">{page.now.name}</h2>
      {!page.available && <p>{t('publicPage.closed')}</p>}
      <p className="font-semibold">
        {t(
          addresses.length === 0
            ? 'publicPage.never'
            : page.on
              ? 'publicPage.on'
              : 'publicPage.off',
        )}
      </p>
      {page.on && page.stopped && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(`publicPage.stopped.${page.stopped}`)}
        </p>
      )}
      <Problem takesFocus text={problem} />
      <News takesFocus text={news} />
      {missing && <NotLoaded isOlderShown onAgain={lookAgain} />}
      {addresses.length === 0 ? (
        page.available && <p>{t('publicPage.afterChoice')}</p>
      ) : (
        <>
          <h3 className="font-semibold">
            {t('publicPage.addresses', { count: addresses.length })}
          </h3>
          <AddressList addresses={addresses} />
          {page.available && isAsking && (
            <ForGoodQuestion
              address={page.start + address.trim()}
              yes={t('publicPage.addYes')}
              busy={busy}
              onYes={() => {
                if (!busy) {
                  void add();
                }
              }}
              onNo={() => {
                setBack(true);
                setAsking(false);
              }}
            />
          )}
          {page.available && !isAsking && (
            <form
              noValidate
              className="grid gap-4"
              onSubmit={(event) => {
                event.preventDefault();
                if (busy) {
                  return;
                }
                if (address.trim() === '') {
                  // Nothing can be taken with it. The server says what an address is like.
                  void add();
                  return;
                }
                setNews(undefined);
                setProblem(undefined);
                setWrong(undefined);
                setAsking(true);
              }}
            >
              <h3 className="font-semibold">{t('publicPage.add')}</h3>
              <p>{t('publicPage.addHelp')}</p>
              <AddressField
                start={page.start}
                value={address}
                wrong={wrong}
                busy={busy}
                startsWithFocus={isBack && !problem && !news}
                onChange={(value) => {
                  setAddress(value);
                  setWrong(undefined);
                }}
              />
              <MainButton label={t(busy ? 'publicPage.adding' : 'publicPage.addNow')} busy={busy} />
            </form>
          )}
        </>
      )}
    </>
  );
}
