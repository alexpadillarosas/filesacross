import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { searchRequests, type FoundPlace, type ListedRequest } from '../../api/requests';
import { heading, isFocusLost } from '../../shared/focus';
import { OutOfDate } from '../../shared/OutOfDate';
import { usePointerRest } from '../../shared/usePointerRest';
import { useRepeatedly } from '../../shared/useRepeatedly';
import { forgetPlace, keepPlace, keptPlace } from './keptPlace';
import type { Search } from './keptSearch';
import { oneAtATime } from './oneAtATime';
import { PartsEnd } from './PartsEnd';
import { Row } from './RequestList';
import { together, useParts } from './useParts';

interface FoundRequestsProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** Another object for each search. */
  asked: Search;
  onSessionChanged: () => void;
}

interface FoundRow extends ListedRequest {
  isSimilar: boolean;
  isByPreviousName: boolean;
}

/** What the server says about all that fit. */
interface About {
  /** What it is the answer to. */
  asked: Search;
  count: number;
  tooShort: boolean;
  tooLong: boolean;
  tooMany: boolean;
  askAgainSeconds: number;
}

const LIST = 'found-requests';
/** So many come without another wish, and so many at most. */
const USUAL = 50;
const MOST = 500;
/** A renewal can wait for another question, which has a limit of its own. */
const LONGEST_RENEWAL = 60_000;

/** Ended by the page itself, and not because it took too long. */
const isUnwanted = ({ aborted, reason }: AbortSignal) =>
  aborted && !(reason instanceof DOMException && reason.name === 'TimeoutError');

const isFinished = ({ status }: ListedRequest) => status === 'COMPLETE' || status === 'CLOSED';

/** Open and finished Requests that fit, the best first. The same for the list and the Map. */
export function FoundRequests(props: FoundRequestsProps) {
  const { practice, email, asked, onSessionChanged } = props;
  const { t } = useTranslation();
  const whose = `${practice} ${email} FOUND`;
  /** Somebody comes back from a Request, to the search that was there. */
  const [back] = useState(() => ({ asked, place: keptPlace(whose) }));
  useEffect(forgetPlace, []);
  /** The last search that has come to an end, whatever that was. */
  const [ended, setEnded] = useState<Search>();
  /** How often another part said that something came or went meanwhile. */
  const [moves, setMoves] = useState(0);
  /** Of the newest refresh, until it is shown. */
  const fresh = useRef<{ about: About; rows: FoundRow[] }>(undefined);
  /** What is shown. */
  const count = useRef<number>(undefined);

  const load = useCallback(
    async (after: FoundPlace | undefined, signal: AbortSignal, again?: number) => {
      const place = back.asked === asked ? back.place : undefined;
      const find = async (from: FoundPlace | undefined, most: number) => {
        const answer = await oneAtATime(
          `${practice} ${email}`,
          (ends) => searchRequests(practice, email, asked, from, most, ends),
          signal,
        );
        return typeof answer === 'string'
          ? answer
          : {
              ...answer,
              rows: answer.found.map(({ request, similar, byPreviousName }) => ({
                ...request,
                isSimilar: similar,
                isByPreviousName: byPreviousName,
              })),
            };
      };
      const wanted = after ? USUAL : Math.max(USUAL, again ?? place?.rows ?? 0);
      try {
        const first = await find(after, Math.min(MOST, wanted));
        if (typeof first === 'string') {
          return first;
        }
        let { rows, next } = first;
        // By what was asked for, because the server can leave some out.
        for (let had = MOST; !after && next && had < wanted; had += MOST) {
          const more = await find(next, Math.min(MOST, wanted - had)).catch((error: unknown) => {
            if (again !== undefined) {
              throw error;
            }
            return undefined;
          });
          if (more === undefined) {
            // The button for the next part is there.
            break;
          }
          if (typeof more === 'string') {
            return more;
          }
          rows = together(rows, more.rows);
          next = more.next;
        }
        const { tooShort, tooLong, tooMany, askAgainSeconds } = first;
        const about = { asked, count: first.count, tooShort, tooLong, tooMany, askAgainSeconds };
        if (again !== undefined) {
          fresh.current = { about, rows };
        } else if (after && first.count !== count.current) {
          setMoves((times) => times + 1);
        }
        return { rows, next, back: place?.id, now: about };
      } finally {
        if (again === undefined && !isUnwanted(signal)) {
          setEnded(asked);
        }
      }
    },
    [practice, email, asked, back],
  );
  const parts = useParts<FoundRow, FoundPlace, About>(load, onSessionChanged, undefined, true);
  const { now, refresh } = parts;
  /** Nobody opens what another search found, under the words of this one. */
  const isOfThis = now?.asked === asked;
  const rows = isOfThis ? parts.rows : undefined;
  const wasAsked = useRef(asked);
  useLayoutEffect(() => {
    if (wasAsked.current !== asked) {
      wasAsked.current = asked;
      // The rows are gone, and one of them can have had the keyboard.
      if (isFocusLost()) {
        heading()?.focus({ preventScroll: true });
      }
    }
  }, [asked]);
  /** How often something changed that the number doesn't say. */
  const [news, setNews] = useState(0);
  const latest = useRef({ rows, now, refresh });
  useEffect(() => {
    latest.current = { rows, now, refresh };
    count.current = now?.count;
  }, [rows, now, refresh]);
  const askAgain = useCallback(async (signal: AbortSignal) => {
    const take = () => {
      const newest = fresh.current;
      fresh.current = undefined;
      return newest;
    };
    take();
    const show = await latest.current.refresh(signal);
    signal.throwIfAborted();
    return { show, found: take() };
  }, []);
  const onAnswer = useCallback(({ show, found }: Awaited<ReturnType<typeof askAgain>>) => {
    if (!found) {
      // Refused, which takes everything away, or somebody pressed something meanwhile.
      show?.();
      return 15;
    }
    const before = latest.current;
    const { about } = found;
    const isSameCount = about.count === before.now?.count && about.tooMany === before.now.tooMany;
    const isSame = isSameCount && JSON.stringify(found.rows) === JSON.stringify(before.rows);
    if (!isSame && show?.() && isSameCount) {
      setNews((times) => times + 1);
    }
    return about.askAgainSeconds;
  }, []);
  const { hasFailed, askNow } = useRepeatedly({
    ...{ ask: askAgain, onAnswer, rest: usePointerRest(LIST) },
    ...{ startAfter: now?.askAgainSeconds, longestWait: LONGEST_RENEWAL },
  });
  useEffect(() => {
    if (moves > 0) {
      // Something can have moved from a later part into one that is there already.
      askNow();
    }
  }, [moves, askNow]);

  const isSearching = ended !== asked;
  const said = !isSearching && isOfThis ? now : undefined;
  const text = () => {
    if (isSearching) {
      return t('search.searching');
    }
    if (!said) {
      return undefined;
    }
    if (said.tooShort) {
      return t('search.tooShort');
    }
    if (said.tooLong) {
      return t('search.tooLong');
    }
    if (said.tooMany) {
      return t('search.tooMany');
    }
    return said.count === 0 ? t('search.none') : t('search.found', { count: said.count });
  };
  const isNothing = said?.count === 0 && !said.tooShort && !said.tooLong && !said.tooMany;
  return (
    <>
      <OutOfDate isShown={hasFailed} />
      <p aria-live="polite">{text()}</p>
      <p aria-live="polite" className="sr-only">
        {news > 0 && <span key={news}>{t('requests.renewed')}</span>}
      </p>
      {isNothing && <p>{t('search.check')}</p>}
      {isNothing && asked.statuses.length > 0 && <p>{t('search.checkStatuses')}</p>}
      {rows?.some(({ isSimilar }) => isSimilar) && <p>{t('search.similarHelp')}</p>}
      {rows && rows.length > 0 && (
        <ul id={LIST} className="grid gap-3">
          {rows.map((request) => (
            <Row
              key={request.id}
              request={request}
              isOpen={!isFinished(request)}
              marks={[
                ...(isFinished(request) ? [t('search.finished')] : []),
                ...(request.isSimilar ? [t('search.similar')] : []),
                ...(request.isByPreviousName ? [t('search.byPreviousName')] : []),
              ]}
              onOpen={() => {
                keepPlace({ whose, rows: rows.length, id: request.id, onlyThose: false });
              }}
            />
          ))}
        </ul>
      )}
      {!isSearching && <PartsEnd of={{ ...parts, rows }} label={t('requests.more')} />}
    </>
  );
}
