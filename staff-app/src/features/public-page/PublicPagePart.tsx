import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import {
  findPublicPage,
  switchPageOff,
  switchPageOn,
  type PublicPage,
  type PublicPageResult,
  type WrongAddress,
} from '../../api/publicPage';
import { LINK } from '../../shared/link';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { AddressField } from './AddressField';
import { AddressList } from './AddressList';
import { ForGoodQuestion } from './ForGoodQuestion';
import { NotLoaded } from './NotLoaded';

interface PublicPagePartProps {
  practice: string;
  /** While the Super Admin acts in it, who sees everything and changes nothing. */
  isHelping: boolean;
  /** Another one means that the checks or the details can have changed. */
  round: string;
  /** Whether that of this practice is on. Nothing while it isn't known here. */
  onKnown: (now: { practice: string; isOn: boolean } | undefined) => void;
  onSessionChanged: () => void;
}

/** The public page in the settings of the practice: switching it on and off, its link and poster. */
export function PublicPagePart(props: PublicPagePartProps) {
  const { practice, isHelping, round, onKnown, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('publicPage.limit');
  const [page, setPage] = useState<PublicPage>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  /** Empty until somebody types. Then the proposal stays away. */
  const [typed, setTyped] = useState<string>();
  const [wrong, setWrong] = useState<WrongAddress>();
  const [problem, setProblem] = useState<string>();
  const [news, setNews] = useState<string>();
  /** Before it is switched off, or an address is taken for good. */
  const [asking, setAsking] = useState<'off' | 'address'>();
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
      const answer = await findPublicPage(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (before !== presses.current) {
        // It can be older than what the press said, and newer than what the press began with.
        setTries((count) => count + 1);
      } else if (answer === undefined) {
        setFailed(true);
        onKnown(undefined);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setFailed(false);
        setPage(answer);
        onKnown({ practice, isOn: answer.on });
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, round, tries, onKnown, onSessionChanged]);

  async function run(answering: Promise<PublicPageResult>, done: string) {
    setBusy(true);
    setWrong(undefined);
    setProblem(undefined);
    setNews(undefined);
    const answer = await answering.catch(() => undefined);
    presses.current++;
    setBusy(false);
    setAsking(undefined);
    setBack(true);
    switch (answer?.result) {
      case 'done':
        setPage(answer.now);
        setFailed(false);
        onKnown({ practice, isOn: answer.now.on });
        setTyped(undefined);
        setNews(done);
        break;
      case 'wrong':
        setWrong(answer);
        break;
      case 'limit':
        setProblem(limitText(answer));
        break;
      case 'refused':
        setProblem(t(`publicPage.refused.${answer.reason}`));
        // Then it is shown as it is now.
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
    setFailed(false);
    setTries(tries + 1);
  };
  const heading = <h2 className="font-bold">{t('publicPage.heading')}</h2>;
  if (!page) {
    return (
      <section className="grid gap-4">
        {heading}
        <p aria-live="polite">{!failed && t('publicPage.loading')}</p>
        {failed && <NotLoaded isOlderShown={false} onAgain={lookAgain} />}
      </section>
    );
  }
  const { addresses, start, missingChecks, version } = page;
  const [newest] = addresses;
  const address = typed ?? page.proposal ?? '';
  const switchOn = () => {
    if (!busy) {
      void run(switchPageOn(practice, version, newest ? undefined : address), t('publicPage.isOn'));
    }
  };
  /** Why it can't be switched on now, instead of the button. Said above where nobody can. */
  const cannotStart = !page.available ? (
    <></>
  ) : missingChecks.length > 0 ? (
    <>
      <p>{t('publicPage.afterCheck')}</p>
      <p className="text-sm">
        {t('publicPage.missingChecks', {
          list: missingChecks.map((one) => t(`practices.kind.${one}`)).join(', '),
        })}
      </p>
    </>
  ) : isHelping ? (
    <p>{t('publicPage.onlyPractice')}</p>
  ) : page.stopped ? (
    <p>
      {t(
        `publicPage.refused.${page.stopped === 'SUSPENDED' ? 'practice-suspended' : 'product-off'}`,
      )}
    </p>
  ) : undefined;
  return (
    <section className="grid gap-4">
      {heading}
      <p>{t(page.available ? 'publicPage.about' : 'publicPage.closed')}</p>
      <Problem takesFocus text={problem} />
      <News takesFocus text={news} />
      {failed && <NotLoaded isOlderShown onAgain={lookAgain} />}
      {!newest &&
        (cannotStart ??
          (asking === 'address' ? (
            <ForGoodQuestion
              address={start + address.trim()}
              yes={t('publicPage.takeYes')}
              busy={busy}
              onYes={switchOn}
              onNo={() => {
                setBack(true);
                setAsking(undefined);
              }}
            />
          ) : (
            <form
              noValidate
              className="grid gap-4"
              onSubmit={(event) => {
                event.preventDefault();
                if (address.trim() === '') {
                  // Nothing can be taken with it. The server says what an address is like.
                  switchOn();
                } else if (!busy) {
                  setNews(undefined);
                  setProblem(undefined);
                  setWrong(undefined);
                  setAsking('address');
                }
              }}
            >
              <AddressField
                start={start}
                value={address}
                wrong={wrong}
                busy={busy}
                startsWithFocus={isBack && !problem}
                onChange={(value) => {
                  setTyped(value);
                  setWrong(undefined);
                }}
              />
              <p className="font-semibold">{t('publicPage.forGood')}</p>
              <MainButton label={t(busy ? 'publicPage.busy' : 'publicPage.switchOn')} busy={busy} />
            </form>
          )))}
      {newest && page.on && (
        <>
          <p className="font-semibold text-ok">{t('publicPage.on')}</p>
          {page.available && (
            <>
              {page.stopped && (
                <p className="rounded-xl bg-needbg px-4 py-3 text-need">
                  {t(`publicPage.stopped.${page.stopped}`)}
                </p>
              )}
              <ShownDetails page={page} />
              <PageLink key={newest.link} link={newest.link} />
              <Link to="/practice/poster" className={LINK}>
                {t('publicPage.toPoster')}
              </Link>
            </>
          )}
        </>
      )}
      {newest && !page.on && (
        <>
          <p className="font-semibold">{t('publicPage.off')}</p>
          <p>{t('publicPage.offMeans')}</p>
          {cannotStart ?? (
            <MainButton
              label={t(busy ? 'publicPage.busy' : 'publicPage.switchOn')}
              busy={busy}
              onClick={switchOn}
            />
          )}
        </>
      )}
      {newest && (
        <>
          <h3 className="font-semibold">
            {t('publicPage.addresses', { count: addresses.length })}
          </h3>
          <AddressList addresses={addresses} />
          <p className="text-sm">{t('publicPage.toChange')}</p>
        </>
      )}
      {newest &&
        page.on &&
        !isHelping &&
        (asking === 'off' ? (
          <SwitchOffQuestion
            busy={busy}
            onYes={() => void run(switchPageOff(practice, version), t('publicPage.isOff'))}
            onNo={() => {
              setAsking(undefined);
            }}
          />
        ) : (
          <TextButton
            label={t('publicPage.switchOff')}
            busy={busy}
            onClick={() => {
              setNews(undefined);
              setProblem(undefined);
              setAsking('off');
            }}
          />
        ))}
    </section>
  );
}

/** Visitors see what was checked last. It is said only when that is something else by now. */
function ShownDetails({ page }: { page: PublicPage }) {
  const { t } = useTranslation();
  const { checked, now } = page;
  if (!checked || (checked.name === now.name && checked.phone === now.phone)) {
    return null;
  }
  const words = ({ name, phone }: PublicPage['now']) => ({
    name,
    phone: phone ? groupPhone(phone) : t('changes.nothing'),
  });
  return (
    <div className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <p>{t('publicPage.lastChecked')}</p>
      <p>{t('publicPage.theySee', words(checked))}</p>
      <p>{t('publicPage.youSaved', words(now))}</p>
    </div>
  );
}

function PageLink({ link }: { link: string }) {
  const { t } = useTranslation();
  const [copied, setCopied] = useState<'copied' | 'copyFailed'>();
  async function copy() {
    setCopied(undefined);
    try {
      await navigator.clipboard.writeText(link);
      setCopied('copied');
    } catch {
      setCopied('copyFailed');
    }
  }
  return (
    <div className="grid gap-1">
      <p>{t('publicPage.link')}</p>
      <a
        href={link}
        target="_blank"
        rel="noreferrer"
        className="justify-self-start rounded py-1 wrap-anywhere text-act underline"
      >
        {link}
      </a>
      <TextButton label={t('publicPage.copy')} onClick={() => void copy()} />
      <p aria-live="polite" className="text-sm">
        {copied && t(`publicPage.${copied}`)}
      </p>
    </div>
  );
}

interface SwitchOffQuestionProps {
  busy: boolean;
  onYes: () => void;
  onNo: () => void;
}

function SwitchOffQuestion({ busy, onYes, onNo }: SwitchOffQuestionProps) {
  const { t } = useTranslation();
  const question = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => {
    question.current?.focus();
  }, []);
  return (
    <div className="grid gap-3 rounded-xl border border-line px-4 py-3">
      <h3 ref={question} tabIndex={-1} className="font-semibold outline-none">
        {t('publicPage.offQuestion')}
      </h3>
      <p>{t('publicPage.offEffect')}</p>
      <MainButton
        label={t(busy ? 'publicPage.busy' : 'publicPage.offYes')}
        busy={busy}
        onClick={onYes}
      />
      <TextButton label={t('publicPage.offNo')} busy={busy} onClick={onNo} />
    </div>
  );
}
