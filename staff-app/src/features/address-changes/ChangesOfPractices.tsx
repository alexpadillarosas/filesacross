import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  decideChangeOfPractice,
  findEndedChangesOfPractices,
  findWaitingChangesOfPractices,
  reverseChangeOfPractice,
  type ChangeOfPractice,
  type ChangeRefusal,
  type ChangesOfPractices as Found,
} from '../../api/addressChanges';
import { Detail } from '../../shared/Detail';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { ChangeCard, type Step } from './ChangeCard';

type List = 'waiting' | 'ended';

/** These are about the practice that proposed it, not about whoever is signed in. */
const OF_THE_PRACTICE = [
  'practice-not-checked',
  'practice-suspended',
  'product-off',
  'entry-own-email',
] as const;

/** After these, the lists show something newer. */
const OUTDATED: readonly (ChangeRefusal | 'not-found')[] = [
  'entry-change-decided',
  'entry-change-not-last',
  'entry-doubtful',
  'not-found',
];

interface ChangesOfPracticesProps {
  /** Of the Super Admin. */
  email: string;
  onSessionChanged: () => void;
}

/** Which practice wants to replace the address of which Old Practice. The Super Admin decides. */
export function ChangesOfPractices({ email, onSessionChanged }: ChangesOfPracticesProps) {
  const { t } = useTranslation();
  const [waiting, setWaiting] = useState<Found>();
  const [ended, setEnded] = useState<Found>();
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
        findWaitingChangesOfPractices(undefined, signal),
        findEndedChangesOfPractices(undefined, signal),
      ]).catch(() => undefined);
      if (closing.signal.aborted) {
        return;
      }
      const [first, second] = answers ?? [];
      if (first === 'session-changed' || second === 'session-changed') {
        onSessionChanged();
      } else if (typeof first === 'object' && typeof second === 'object') {
        setWaiting(first);
        setEnded(second);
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
    const last = (list === 'waiting' ? waiting : ended)?.changes.at(-1)?.change.id;
    const closing = closed.current;
    if (!last || !closing) {
      return;
    }
    setBusy(list);
    setMoreFailed(undefined);
    const signal = AbortSignal.any([closing.signal, AbortSignal.timeout(20_000)]);
    const find = list === 'waiting' ? findWaitingChangesOfPractices : findEndedChangesOfPractices;
    const answer = await find(last, signal).catch(() => 'failed' as const);
    if (closing.signal.aborted) {
      return;
    }
    setBusy(undefined);
    if (typeof answer === 'object') {
      // The list can have been loaded again meanwhile. Then this part may not follow its end.
      (list === 'waiting' ? setWaiting : setEnded)((now) =>
        now?.changes.at(-1)?.change.id === last
          ? { changes: [...now.changes, ...answer.changes], more: answer.more }
          : now,
      );
      return;
    }
    setMoreFailed(list);
    if (answer === 'session-changed') {
      onSessionChanged();
    }
  }

  const textOf = (why: ChangeRefusal | 'failed') => {
    const ofPractice = OF_THE_PRACTICE.find((one) => one === why);
    return ofPractice ? t(`change.practices.${ofPractice}`) : t(`change.refused.${why}`);
  };
  async function act({ practice, change }: ChangeOfPractice, step: Step) {
    setNews(undefined);
    setProblem(undefined);
    const result = await (
      step === 'reverse'
        ? reverseChangeOfPractice(practice, change.id, email)
        : decideChangeOfPractice(practice, change.id, step === 'approve', email)
    ).catch(() => 'failed' as const);
    if (typeof result === 'object') {
      setNews(t(`change.done.${result.state}`));
    } else if (result === 'session-changed') {
      onSessionChanged();
      return textOf('failed');
    } else if (result === 'failed' || !OUTDATED.includes(result)) {
      return textOf(result === 'not-found' ? 'failed' : result);
    } else {
      setProblem(result === 'not-found' ? t('change.practices.gone') : textOf(result));
    }
    if (step !== 'reverse' && result !== 'entry-doubtful') {
      // It waits no more, also when the lists can't be loaded again now.
      setWaiting(
        (before) =>
          before && {
            ...before,
            changes: before.changes.filter((one) => one.change.id !== change.id),
          },
      );
    }
    reload();
    return undefined;
  }

  const list = (which: List, found: Found) => (
    <>
      <ul className="grid gap-5">
        {found.changes.map((one) => {
          const { change } = one;
          const isApproved = change.state === 'APPROVED';
          // After a wrong approval, somebody must still hear of what went to the wrong address.
          const wasApproved = isApproved || change.state === 'REVERSED';
          // Its time can be over before the job has moved it to the others.
          const isWaiting = change.state === 'WAITING' || change.state === 'WAITS_FOR_SUPER_ADMIN';
          const steps: Step[] = isWaiting
            ? change.own
              ? ['reject']
              : ['approve', 'reject']
            : isApproved
              ? ['reverse']
              : [];
          return (
            <li key={`${change.id} ${change.state} ${String(change.possibleDuplicate)}`}>
              <ChangeCard
                change={change}
                level={3}
                somebody={t('call.somebodyElsewhere')}
                steps={steps}
                isShared={one.sharedEmail}
                act={(step) => act(one, step)}
                details={
                  <>
                    <Detail label={t('change.practices.practice')}>{one.practiceName}</Detail>
                    {(which === 'waiting' || wasApproved) && (
                      <Detail
                        label={t(
                          wasApproved ? 'change.practices.sentToNew' : 'change.practices.onHold',
                        )}
                      >
                        {t('change.practices.numbers', {
                          requests: one.requests,
                          practices: one.practices,
                        })}
                      </Detail>
                    )}
                  </>
                }
              />
            </li>
          );
        })}
      </ul>
      <Problem text={moreFailed === which ? t('change.practices.loadFailed') : undefined} />
      {found.more && (
        <TextButton
          label={t(
            busy === which
              ? 'change.practices.loading'
              : which === 'waiting'
                ? 'change.practices.more'
                : 'change.practices.older',
          )}
          busy={busy !== undefined}
          onClick={() => void more(which)}
        />
      )}
    </>
  );
  const loadProblem = failed && (
    <>
      <Problem text={t('change.practices.loadFailed')} />
      <TextButton label={t('change.again')} onClick={reload} />
    </>
  );
  return (
    <section className="grid gap-3">
      <h2 className="text-lg font-bold">{t('change.practices.title')}</h2>
      <p>{t('change.practices.help')}</p>
      <News takesFocus text={news} />
      <Problem takesFocus text={problem} />
      {loadProblem}
      {!waiting || !ended ? (
        <p aria-live="polite">{!failed && t('change.practices.loading')}</p>
      ) : (
        <>
          {waiting.changes.length === 0 && <p>{t('change.practices.noneWaits')}</p>}
          {list('waiting', waiting)}
          <h2 className="text-lg font-bold">{t('change.practices.others')}</h2>
          {ended.changes.length === 0 && <p>{t('change.practices.none')}</p>}
          {list('ended', ended)}
        </>
      )}
    </section>
  );
}
