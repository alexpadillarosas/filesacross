import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  decideCallOfPractice,
  findCallsOfPractices,
  findWaitingCallsOfPractices,
  type CallOfPractice,
  type CallRefusal,
  type CallsOfPractices as Found,
} from '../../api/oldPracticeCalls';
import { Detail } from '../../shared/Detail';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { CallQuestion } from './CallQuestion';
import { ListingLink } from '../../shared/ListingLink';
import { resultOf } from './resultOf';

/** These are about the practice that called, not about whoever is signed in. */
const OF_THE_PRACTICE = [
  'practice-not-checked',
  'practice-suspended',
  'product-off',
  'entry-doubtful',
  'entry-address-stopped',
  'entry-email-stopped',
  'entry-change-waits',
] as const;

type List = 'waiting' | 'others';

interface CallsOfPracticesProps {
  /** Of the Super Admin. */
  email: string;
  onSessionChanged: () => void;
}

/** Which practice called which Old Practice. The Super Admin can be the second person. */
export function CallsOfPractices({ email, onSessionChanged }: CallsOfPracticesProps) {
  const { t } = useTranslation();
  const [waiting, setWaiting] = useState<Found>();
  const [others, setOthers] = useState<Found>();
  const [failed, setFailed] = useState(false);
  /** The list whose next part is asked for, and the one where that failed. */
  const [busy, setBusy] = useState<List>();
  const [moreFailed, setMoreFailed] = useState<List>();
  const [tries, setTries] = useState(0);
  const [news, setNews] = useState<string>();
  const [problem, setProblem] = useState<string>();
  /** Of the page as it is now. A new one stops what an earlier one still asks. */
  const closed = useRef<AbortController>(undefined);

  useEffect(() => {
    const closing = new AbortController();
    closed.current = closing;
    async function load() {
      const signal = AbortSignal.any([closing.signal, AbortSignal.timeout(20_000)]);
      const answers = await Promise.all([
        findWaitingCallsOfPractices(undefined, signal),
        findCallsOfPractices(undefined, signal),
      ]).catch(() => undefined);
      if (closing.signal.aborted) {
        return;
      }
      const [first, second] = answers ?? [];
      if (first === 'session-changed' || second === 'session-changed') {
        onSessionChanged();
      } else if (typeof first === 'object' && typeof second === 'object') {
        setWaiting(first);
        setOthers(second);
      } else {
        setFailed(true);
      }
    }
    void load();
    return () => {
      closing.abort();
    };
  }, [tries, onSessionChanged]);

  /** What is there stays until the answer, so that the page doesn't jump. */
  const reload = () => {
    setFailed(false);
    setMoreFailed(undefined);
    setBusy(undefined);
    setTries((before) => before + 1);
  };

  async function more(list: List) {
    const last = (list === 'waiting' ? waiting : others)?.calls.at(-1)?.call.id;
    const closing = closed.current;
    if (!last || !closing) {
      return;
    }
    setBusy(list);
    setMoreFailed(undefined);
    const signal = AbortSignal.any([closing.signal, AbortSignal.timeout(20_000)]);
    const find = list === 'waiting' ? findWaitingCallsOfPractices : findCallsOfPractices;
    const answer = await find(last, signal).catch(() => 'failed' as const);
    if (closing.signal.aborted) {
      return;
    }
    setBusy(undefined);
    if (typeof answer === 'object') {
      // The list can have been loaded again meanwhile. Then this part may not follow its end.
      (list === 'waiting' ? setWaiting : setOthers)((now) =>
        now?.calls.at(-1)?.call.id === last
          ? { calls: [...now.calls, ...answer.calls], more: answer.more }
          : now,
      );
      return;
    }
    setMoreFailed(list);
    if (answer === 'session-changed') {
      onSessionChanged();
    }
  }

  const textOf = (why: CallRefusal | 'failed') => {
    const ofPractice = OF_THE_PRACTICE.find((one) => one === why);
    return ofPractice ? t(`call.practices.${ofPractice}`) : t(`call.refused.${why}`);
  };
  async function decide({ practice, call }: CallOfPractice, listed: boolean) {
    setNews(undefined);
    setProblem(undefined);
    const result = await decideCallOfPractice(practice, call.id, listed, email).catch(
      () => 'failed' as const,
    );
    if (typeof result === 'object') {
      setNews(t(`call.practices.done.${resultOf(result)}`));
    } else if (result === 'entry-call-decided' || result === 'entry-doubtful') {
      setProblem(textOf(result));
    } else if (result === 'not-found') {
      setProblem(t('call.practices.gone'));
    } else if (result === 'session-changed') {
      onSessionChanged();
      return textOf('failed');
    } else {
      return textOf(result);
    }
    if (result !== 'entry-doubtful') {
      // It waits no more, also when the lists can't be loaded again now.
      setWaiting(
        (before) =>
          before && { ...before, calls: before.calls.filter((one) => one.call.id !== call.id) },
      );
    }
    reload();
    return undefined;
  }

  const loadProblem = failed && (
    <>
      <Problem text={t('call.practices.loadFailed')} />
      <TextButton label={t('call.again')} onClick={reload} />
    </>
  );
  if (!waiting || !others) {
    return (
      <>
        <p aria-live="polite">{!failed && t('call.practices.loading')}</p>
        {loadProblem}
      </>
    );
  }
  return (
    <>
      <p>{t('call.practices.help')}</p>
      <News takesFocus text={news} />
      <Problem takesFocus text={problem} />
      {loadProblem}
      <section className="grid gap-3">
        <h2 className="text-lg font-bold">{t('call.waiting')}</h2>
        {waiting.calls.length === 0 ? (
          <p>{t('call.waitingNone')}</p>
        ) : (
          <p>{t('call.practices.waitingHelp')}</p>
        )}
        <ul className="grid gap-5">
          {waiting.calls.map((one) => (
            <li key={one.call.id} className="grid gap-3">
              <CallDetails of={one} />
              <CallQuestion
                // A "yes" that was chosen before can't be given any more.
                key={String(one.call.possibleDuplicate)}
                call={one.call}
                level={3}
                somebody={t('call.somebodyElsewhere')}
                decide={(listed) => decide(one, listed)}
              />
            </li>
          ))}
        </ul>
        <Problem text={moreFailed === 'waiting' ? t('call.practices.loadFailed') : undefined} />
        {waiting.more && (
          <TextButton
            label={t(busy === 'waiting' ? 'call.practices.loading' : 'call.waitingMore')}
            busy={busy !== undefined}
            onClick={() => void more('waiting')}
          />
        )}
      </section>
      <section className="grid gap-3">
        <h2 className="text-lg font-bold">{t('call.practices.others')}</h2>
        {others.calls.length === 0 && <p>{t('call.practices.none')}</p>}
        <ul className="grid gap-3">
          {others.calls.map((one) => (
            <li key={one.call.id} className="rounded-xl border border-line px-4 py-3">
              <CallDetails of={one} isWhole />
            </li>
          ))}
        </ul>
        <Problem text={moreFailed === 'others' ? t('call.practices.loadFailed') : undefined} />
        {others.more && (
          <TextButton
            label={t(busy === 'others' ? 'call.practices.loading' : 'call.practices.older')}
            busy={busy !== undefined}
            onClick={() => void more('others')}
          />
        )}
      </section>
    </>
  );
}

/** Without what the question below it says, unless it is the whole call. */
function CallDetails({ of, isWhole = false }: { of: CallOfPractice; isWhole?: boolean }) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const { practiceName, call } = of;
  const { oldPractice, calledBy, calledAt, decidedBy, decidedBySuperAdmin, endedAt } = call;
  const second = decidedBySuperAdmin ? t('call.filesAcross') : decidedBy;
  return (
    <dl className="grid gap-2">
      <Detail label={t('directory.entryTitle')}>
        {t('directory.place', {
          name: oldPractice.name,
          suburb: oldPractice.suburb,
          state: oldPractice.state,
        })}
      </Detail>
      <Detail label={t('call.practices.practice')}>{practiceName}</Detail>
      {isWhole && (
        <>
          <Detail label={t('call.practices.calledBy')}>
            {t('call.practices.at', {
              by: calledBy ?? t('call.somebodyElsewhere'),
              moment: momentText(calledAt),
            })}
          </Detail>
          <Detail label={t('call.phoneCalled')}>{groupPhone(call.phone)}</Detail>
          <Detail label={t('call.listingFound')}>
            <ListingLink address={call.listing} text="call.openListing" />
          </Detail>
          <Detail label={t('call.emailGiven')}>{call.email}</Detail>
          {second && endedAt && (
            <Detail label={t('call.practices.second')}>
              {t('call.practices.at', { by: second, moment: momentText(endedAt) })}
            </Detail>
          )}
          <Detail label={t('call.practices.result')}>
            {t(`call.practices.state.${resultOf(call)}`)}
          </Detail>
        </>
      )}
    </dl>
  );
}
