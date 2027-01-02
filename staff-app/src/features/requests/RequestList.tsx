import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { findOpenMark } from '../../api/openRequests';
import {
  listRequests,
  type EndedMeanwhile,
  type ListedRequest,
  type RequestPlace,
} from '../../api/requests';
import { longDate } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { OutOfDate } from '../../shared/OutOfDate';
import { ToggleButton } from '../../shared/ToggleButton';
import { useDateText } from '../../shared/useDateText';
import { useNamesHidden } from '../../shared/useNamesHidden';
import { usePlaceText } from '../../shared/usePlaceText';
import { usePointerRest } from '../../shared/usePointerRest';
import { useRepeatedly } from '../../shared/useRepeatedly';
import { PartsEnd } from './PartsEnd';
import { forgetPlace, keepPlace, keptPlace } from './keptPlace';
import { together, useParts } from './useParts';
import { useStatusText } from './useStatusText';

interface RequestListProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  list: 'OPEN' | 'FINISHED';
  /** A Request that had the keyboard before this list was here. */
  startAt?: string | undefined;
  onSessionChanged: () => void;
}

const LIST = 'list-of-requests';
/** As many rows are loaded at most to find where somebody was. */
const LONGEST_SEARCH = 500;

/** Each Request in its own row, in the order of the server. */
export function RequestList(props: RequestListProps) {
  const { practice, email, list, startAt, onSessionChanged } = props;
  const { t } = useTranslation();
  const whose = `${practice} ${email} ${list}`;
  /** Somebody comes back from a Request. Everything is asked for again, so nothing old is shown. */
  const [back] = useState(() =>
    startAt ? { rows: 0, id: startAt, onlyThose: false } : keptPlace(whose),
  );
  useEffect(forgetPlace, []);
  const [meanwhile, setMeanwhile] = useState<EndedMeanwhile[]>([]);
  /** How many must be sent again, when the server knows. */
  const [toSendAgain, setToSendAgain] = useState<number>();
  const [onlyThose, setOnlyThose] = useState(back?.onlyThose ?? false);
  const load = useCallback(
    async (after: RequestPlace | undefined, signal: AbortSignal, again?: number) => {
      const answer = await listRequests(practice, email, list, after, signal);
      if (typeof answer === 'string') {
        return answer;
      }
      if (!after) {
        setMeanwhile(answer.endedMeanwhile ?? []);
        setToSendAgain(answer.toSendAgain ?? undefined);
      }
      const { now } = answer;
      let { requests: rows, next } = answer;
      const hasAll = () =>
        rows.filter((one) => one.toSendAgain).length >= (answer.toSendAgain ?? Infinity);
      const isEnough = () =>
        (!onlyThose || hasAll()) &&
        rows.length >= (again ?? back?.rows ?? 0) &&
        (again !== undefined ||
          !startAt ||
          rows.length >= LONGEST_SEARCH ||
          rows.some(({ id }) => id === startAt));
      while (!after && next && !isEnough()) {
        const more = await listRequests(practice, email, list, next, signal).catch(
          (error: unknown) => {
            if (again !== undefined) {
              throw error;
            }
            return undefined;
          },
        );
        if (more === undefined) {
          // The button for the next part is there.
          break;
        }
        if (typeof more === 'string') {
          return more;
        }
        rows = together(rows, more.requests);
        next = more.next;
      }
      return { rows, next: onlyThose && hasAll() ? undefined : next, back: back?.id, now };
    },
    [practice, email, list, back, startAt, onlyThose],
  );
  const parts = useParts(load, onSessionChanged);
  const rows = onlyThose ? parts.rows?.filter((one) => one.toSendAgain) : parts.rows;
  const { hasFailed, news } = useFreshRows(practice, email, parts, onSessionChanged);
  return (
    <>
      <OutOfDate isShown={hasFailed} />
      <p aria-live="polite" className="sr-only">
        {news > 0 && <span key={news}>{t('requests.renewed')}</span>}
      </p>
      {list === 'OPEN' && rows && !parts.now && <p>{t('requests.tooMany')}</p>}
      {meanwhile.map((one) => (
        <AfterSuspension key={one.from} of={one} />
      ))}
      {(Boolean(toSendAgain) || onlyThose) && (
        <ToggleButton
          label={t('requests.toSendAgain', { count: toSendAgain ?? 0 })}
          isPressed={onlyThose}
          onPress={setOnlyThose}
        />
      )}
      {rows?.length === 0 && (
        <p>{t(onlyThose ? 'requests.noneToSendAgain' : `requests.empty.${list}`)}</p>
      )}
      {rows && rows.length > 0 && (
        <ul id={LIST} className="grid gap-3">
          {rows.map((request) => (
            <Row
              key={request.id}
              request={request}
              isOpen={list === 'OPEN'}
              onOpen={() => {
                keepPlace({ whose, rows: parts.rows?.length ?? 0, id: request.id, onlyThose });
              }}
            />
          ))}
        </ul>
      )}
      <PartsEnd of={parts} label={t('requests.more')} />
    </>
  );
}

type Mark = Awaited<ReturnType<typeof findOpenMark>>;

/**
 * Asks whether the list changed, and then for its rows. Finished ones, and too many open ones, have
 * nothing to ask with.
 */
function useFreshRows(
  practice: string,
  email: string,
  {
    now,
    refresh,
    clear,
  }: Pick<ReturnType<typeof useParts<ListedRequest, RequestPlace>>, 'now' | 'refresh' | 'clear'>,
  onSessionChanged: () => void,
) {
  /** How often it changed. */
  const [news, setNews] = useState(0);
  const latest = useRef({ now, refresh });
  useEffect(() => {
    latest.current = { now, refresh };
  }, [now, refresh]);
  const ask = useCallback(
    async (signal: AbortSignal): Promise<{ found: Mark; show?: (() => boolean) | undefined }> => {
      const found = await findOpenMark(practice, email, signal);
      signal.throwIfAborted();
      const isSame =
        typeof found === 'string' || (found.mark && found.mark === latest.current.now?.mark);
      return isSame ? { found } : { found, show: await latest.current.refresh(signal) };
    },
    [practice, email],
  );
  const onAnswer = useCallback(
    ({ found, show }: Awaited<ReturnType<typeof ask>>) => {
      if (typeof found === 'string') {
        clear(found);
        onSessionChanged();
        return 15;
      }
      // Without a mark, nobody knows whether it changed.
      const hadMark = latest.current.now !== undefined;
      if (show?.() && hadMark) {
        setNews((before) => before + 1);
      }
      return found.askAgainSeconds;
    },
    [clear, onSessionChanged],
  );
  const rest = usePointerRest(LIST);
  const { hasFailed } = useRepeatedly({
    ...{ ask, onAnswer, rest },
    startAfter: now?.askAgainSeconds,
  });
  return { hasFailed, news };
}

/** What ended while the practice was suspended that time, because that time runs on. */
function AfterSuspension({ of: { from, to, count, signedUntil } }: { of: EndedMeanwhile }) {
  const { t } = useTranslation();
  const dateText = useDateText();
  return (
    <p className="rounded-xl bg-needbg px-4 py-3 text-need">
      {t('requests.endedMeanwhile', {
        count,
        from: dateText(from),
        to: dateText(to),
        signed: dateText(signedUntil),
      })}
    </p>
  );
}

/** One under the other on a phone, and side by side where there is room. */
export function Row(props: {
  request: ListedRequest;
  isOpen: boolean;
  /** What a search says about it. */
  marks?: string[];
  onOpen: () => void;
}) {
  const { request, isOpen, marks = [], onOpen } = props;
  const { t, i18n } = useTranslation();
  const dateText = useDateText();
  const statusText = useStatusText();
  const placeText = usePlaceText();
  const { areHidden } = useNamesHidden();
  const { id, patient, oldPractice, appointment, reference, days, since } = request;
  const { aboutToLeave, addressNews, toSendAgain, emailState, pausedUntil, askedOn } = request;
  const { linkEndsOn, linkOver } = request;
  const isAddressRight = addressNews === 'REPLACED' || addressNews === 'CONFIRMED_AGAIN';
  // Before it leaves again, nobody has to do anything. And only one that can be sent now says so.
  const news =
    aboutToLeave || !addressNews
      ? undefined
      : isAddressRight && !toSendAgain
        ? t(`requests.addressNewsOnly.${addressNews}`)
        : t(`requests.addressNews.${addressNews}`);
  // What became of the old email doesn't matter any more then, or once the address is another one.
  const problem = `requests.emailProblem.${aboutToLeave || isAddressRight ? '' : (emailState ?? '')}`;
  return (
    <li data-request={id} className="grid gap-2 rounded-xl border border-line px-4 py-3">
      <Link
        id={id}
        to={`/requests/${id}`}
        onClick={onOpen}
        className="justify-self-start rounded font-semibold wrap-anywhere text-act underline"
      >
        {areHidden ? reference : patient}
      </Link>
      {marks.length > 0 && (
        <p className="flex flex-wrap gap-2 text-sm font-semibold">
          {marks.map((mark) => (
            <span key={mark} className="rounded-lg border-2 border-soft px-2 py-0.5">
              {mark}
            </span>
          ))}
        </p>
      )}
      <dl className="grid gap-2 sm:grid-cols-2 lg:grid-cols-5 @max-4xl/beside:grid-cols-2">
        <Detail label={t('directory.entryTitle')}>
          {placeText(oldPractice)}
          {request.namedAs && (
            <span className="block font-normal">
              {t('requests.onForm', { name: request.namedAs })}
            </span>
          )}
        </Detail>
        <Detail label={t('requests.status')}>
          {statusText(request)}
          {aboutToLeave && <span className="block">{t('requests.aboutToLeave')}</span>}
          {isOpen && request.rejected && (
            <span className="block text-need">{t('requests.entryRejected')}</span>
          )}
          {isOpen && request.twice && (
            <span className="block text-need">{t('requests.entryTwice')}</span>
          )}
          {request.locked && <span className="block text-need">{t('requests.linkLocked')}</span>}
          {request.onHold && <span className="block text-need">{t('requests.onHold')}</span>}
          {pausedUntil && (
            <span className="block">
              {t('requests.pausedUntil', { day: longDate(pausedUntil, i18n.language) })}
            </span>
          )}
          {request.needsAction && (
            <span className="block font-bold text-need">{t('requests.needsYou')}</span>
          )}
          {request.callAgainOn && (
            <span className="block">
              {t('requests.callAgainOn', { day: longDate(request.callAgainOn, i18n.language) })}
            </span>
          )}
          {askedOn && (
            <span className="block">
              {t('requests.askedOn', { day: longDate(askedOn, i18n.language) })}
            </span>
          )}
          {linkEndsOn && (
            <span className="block text-need">
              {linkOver
                ? t('requests.linkOver')
                : t('requests.linkEndsOn', { day: longDate(linkEndsOn, i18n.language) })}
            </span>
          )}
          {request.hasNotes && <span className="block">{t('requests.hasNotes')}</span>}
          {i18n.exists(problem) && (
            <span className="block text-need">
              {t(problem as 'requests.emailProblem.RETURNED')}
            </span>
          )}
          {news && <span className="block text-need">{news}</span>}
        </Detail>
        {isOpen ? (
          <Detail label={t('requests.waiting')}>{t('requests.days', { count: days })}</Detail>
        ) : (
          <Detail label={t('requests.ended')}>{dateText(since)}</Detail>
        )}
        {appointment && (
          <Detail label={t('requests.appointment')}>{longDate(appointment, i18n.language)}</Detail>
        )}
        {!areHidden && <Detail label={t('requests.reference')}>{reference}</Detail>}
      </dl>
    </li>
  );
}
