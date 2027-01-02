import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { Task } from '../../api/needsYou';
import type { DirectoryStart } from '../../shared/directoryStart';
import { heading, isFocusLost } from '../../shared/focus';
import { OutOfDate } from '../../shared/OutOfDate';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useNamesHidden } from '../../shared/useNamesHidden';
import { CALLS, EVERYTHING, forgetTask, keepTask, keptTask, nextOf } from './keptTask';
import { WHAT_TO_DO } from './places';
import { TaskList } from './TaskList';
import { useNeedsYou } from './useNeedsYou';

interface NeedsYouListProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** Only whom to phone. */
  isCalls: boolean;
  /** The part with the files of a Request. */
  recordPlace: string;
  onSessionChanged: () => void;
}

const LIST = 'list-of-tasks';

/** What had the keyboard before other rows came, and the rows of that moment. */
interface Look {
  id: string;
  ids: string[];
}

const rowsNow = () => [...document.querySelectorAll<HTMLElement>(`#${LIST} [data-task]`)];
const idsNow = () => rowsNow().map(({ dataset }) => dataset.task ?? '');

/** The same row as before, or the next one that is still there. */
const linkAfter = ({ id, ids }: Look) => {
  const next = nextOf(ids, id, new Set(idsNow()));
  return rowsNow()
    .find(({ dataset }) => dataset.task === next)
    ?.querySelector('a');
};

/**
 * Everything that waits for this person, or only the calls. The server decides what is here and in which
 * order, and this counts the rows. Nobody can take one away by hand.
 */
export function NeedsYouList(props: NeedsYouListProps) {
  const { practice, email, isCalls, recordPlace, onSessionChanged } = props;
  const { t } = useTranslation();
  const { areHidden } = useNamesHidden();
  const whose = `${practice} ${email}`;
  /** Somebody comes back from what they opened. */
  const [back] = useState(() => keptTask(whose));
  useEffect(forgetTask, []);
  const look = useRef<Look>(undefined);
  const onChange = useCallback(() => {
    const row = document.activeElement?.closest<HTMLElement>(`#${LIST} [data-task]`);
    const id = row?.dataset.task;
    look.current = id === undefined ? undefined : { id, ids: idsNow() };
  }, []);
  const { shown, hasFailed, askNow } = useNeedsYou({
    ...{ practice, email, onChange, onSessionChanged },
    list: LIST,
  });
  const isThere = shown !== undefined;
  useEffect(() => {
    if (isThere && back && (isFocusLost() || document.activeElement === heading())) {
      linkAfter(back)?.focus();
    }
  }, [isThere, back]);
  useLayoutEffect(() => {
    const before = look.current;
    look.current = undefined;
    if (before && isFocusLost()) {
      (linkAfter(before) ?? heading())?.focus({ preventScroll: true });
    }
  }, [shown]);

  if (!shown) {
    return (
      <>
        <p aria-live="polite">{!hasFailed && t('requests.loading')}</p>
        <Problem text={hasFailed ? t('requests.failed') : undefined} />
        {hasFailed && <TextButton label={t('directory.again')} onClick={askNow} />}
      </>
    );
  }
  const calls = shown.tasks.filter(({ call }) => call);
  const tasks = isCalls ? calls : shown.tasks;
  const count = tasks.length;
  const linkOf = (task: Task) => {
    const { entry, request, pack, step } = task;
    if (entry) {
      const state: DirectoryStart = { entry, practice, email };
      return { to: '/old-practices', state };
    }
    if (step === 'CORRECT_FORM') {
      return { to: `/prepare/${pack ?? ''}` };
    }
    return {
      to: `/requests/${request ?? ''}#${step === 'OPEN_RECORD' ? recordPlace : WHAT_TO_DO}`,
    };
  };
  return (
    <>
      <OutOfDate isShown={hasFailed} />
      {hasFailed && <TextButton label={t('directory.again')} onClick={askNow} />}
      <nav aria-label={t('needsYou.filter')} className="flex flex-wrap gap-3">
        <Filter to={EVERYTHING} isOn={!isCalls}>
          {t('needsYou.everything', { count: shown.tasks.length })}
        </Filter>
        <Filter to={CALLS} isOn={isCalls}>
          {t('needsYou.calls', { count: calls.length })}
        </Filter>
      </nav>
      <p aria-live="polite" className="sr-only">
        {t(isCalls ? 'needsYou.newsCalls' : 'needsYou.news', { count })}
      </p>
      {count === 0 ? (
        <p>{t(isCalls ? 'needsYou.noCalls' : 'needsYou.nothing')}</p>
      ) : (
        <>
          <p>{t('needsYou.order')}</p>
          <TaskList
            id={LIST}
            {...{ tasks, areHidden, linkOf }}
            today={shown.today}
            onOpen={({ id }) => {
              keepTask({ whose, isCalls, id, ids: tasks.map((one) => one.id) });
            }}
          />
        </>
      )}
    </>
  );
}

function Filter({ to, isOn, children }: { to: string; isOn: boolean; children: string }) {
  return (
    <Link
      to={to}
      replace
      aria-current={isOn ? 'page' : undefined}
      className={`flex min-h-11 items-center rounded-xl border-2 border-act px-4 py-2 font-semibold ${isOn ? 'bg-act text-on' : 'text-act'}`}
    >
      {children}
    </Link>
  );
}
