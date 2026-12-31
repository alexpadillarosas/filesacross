import { useEffect, useLayoutEffect, useState, type ReactNode, type RefObject } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { OpenRequest } from '../../api/openRequests';
import { OutOfDate } from '../../shared/OutOfDate';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useNamesHidden } from '../../shared/useNamesHidden';
import { isLetGoElsewhere, isPlainPress } from '../../shared/plainPress';
import { Boats, useBoatText, type Opening, type StatusText } from './Boat';
import { whatChanged } from './changes';
import { layOut, type MapIsland, type MapLayout, type Slots } from './layout';
import {
  islandId,
  keepFocus,
  MAP,
  moveFrom,
  OWN_ISLAND,
  startAtBoat,
  stopMoving,
  type OnMap,
} from './look';
import { SeaRoutes } from './SeaRoutes';
import { useOpenRequests } from './useOpenRequests';

const AFTER_MAP = 'after-map';

interface RequestMapProps extends Partial<Opening> {
  practice: string;
  /** Its name, once it is known. */
  name: string | undefined;
  /** Of whoever is signed in. */
  email: string;
  /** Where each island stands. It is kept for as long as the page is open. */
  slotsRef: RefObject<Slots>;
  /** A Request that had the keyboard before the Map was here. */
  startAt: string | undefined;
  statusText: StatusText;
  /** In place of the Map when there are too many Requests to draw. */
  list: ReactNode;
  /** With each question to the server. */
  onAsk: () => void;
  /** The open Requests, or nothing when there is no Map, also because there are too many of them. */
  onShown?: ((requests: OpenRequest[] | undefined, isTooMany: boolean) => void) | undefined;
  onSessionChanged: () => void;
}

const NOTHING: OnMap = {};
const noPress = () => undefined;

interface News {
  /** Of the answer that it is about. */
  number: number;
  text: string | undefined;
  areHidden: boolean;
}

/**
 * The own practice in the middle, the Old Practices around it, and a paper boat for each open
 * Request. For a keyboard and a screen reader it is a list of islands, each with its boats.
 */
export function RequestMap(props: RequestMapProps) {
  const { name, statusText, startAt, list, onShown } = props;
  const opening = { open: props.open ?? NOTHING, onOpen: props.onOpen ?? noPress };
  const { t } = useTranslation();
  const { areHidden } = useNamesHidden();
  const { shown, hasFailed, askNow } = useOpenRequests(props);
  const look = shown?.look;
  const isFirst = shown?.number === 1;
  useLayoutEffect(() => {
    if (!look) {
      return;
    }
    moveFrom(look);
    keepFocus(look);
    if (isFirst && startAt) {
      startAtBoat(startAt);
    }
  }, [look, isFirst, startAt]);
  useEffect(() => {
    const lessMotion = matchMedia('(prefers-reduced-motion: reduce)');
    lessMotion.addEventListener('change', stopMoving);
    return () => {
      lessMotion.removeEventListener('change', stopMoving);
    };
  }, []);
  const isTooMany = shown?.isTooMany ?? false;
  const onMap = isTooMany ? undefined : shown?.requests;
  useLayoutEffect(() => {
    onShown?.(onMap, isTooMany);
  }, [onMap, isTooMany, onShown]);
  useLayoutEffect(
    () => () => {
      onShown?.(undefined, false);
    },
    [onShown],
  );
  const boatText = useBoatText(statusText);
  const [news, setNews] = useState<News>();

  if (!shown) {
    return (
      <>
        <p aria-live="polite">{!hasFailed && t('requests.loading')}</p>
        <Problem text={hasFailed ? t('requests.failed') : undefined} />
        {hasFailed && <TextButton label={t('directory.again')} onClick={askNow} />}
      </>
    );
  }
  const { number, requests, before, slots } = shown;
  const layout = layOut(requests, slots, areHidden);
  const newsNow = () => {
    const change = before && whatChanged(before, requests);
    if (!change) {
      return undefined;
    }
    if (change.what === 'many') {
      return t('map.changed', { count: change.count });
    }
    const boat = boatIn(
      change.what === 'gone' ? layOut(before, slots, areHidden) : layout,
      change.request.id,
    );
    return boat && t(`map.news.${change.what}`, { boat: boatText(boat) });
  };
  if (news?.number !== number) {
    setNews({ number, text: newsNow(), areHidden });
  } else if (news.areHidden !== areHidden) {
    // It has a name that is hidden now, and nothing new happened.
    setNews({ number, text: undefined, areHidden });
  }
  if (shown.isTooMany) {
    return (
      <>
        <OutOfDate isShown={hasFailed} />
        <p>{t('map.tooMany')}</p>
        {list}
      </>
    );
  }
  return (
    <>
      <OutOfDate isShown={hasFailed} />
      <p aria-live="polite" className="sr-only">
        {news && <span key={news.number}>{news.text}</span>}
      </p>
      {requests.length === 0 ? (
        <p>{t('map.empty')}</p>
      ) : (
        <a
          href={`#${AFTER_MAP}`}
          className="sr-only justify-self-start rounded py-1 text-act underline focus:not-sr-only"
          onClick={(event) => {
            // The address stays as it is.
            event.preventDefault();
            document.getElementById(AFTER_MAP)?.focus();
          }}
        >
          {t('map.skip')}
        </a>
      )}
      <Sea layout={layout} name={name} statusText={statusText} {...opening} />
      <span id={AFTER_MAP} tabIndex={-1} className="sr-only">
        {t('map.end')}
      </span>
    </>
  );
}

function boatIn({ before, arrived, islands }: MapLayout, id: string) {
  const ofOthers = islands.flatMap(({ there, between }) => [...there, ...between]);
  return [...before, ...arrived, ...ofOthers].find(({ request }) => request.id === id);
}

const ISLAND =
  'relative z-[1] mx-auto grid place-content-center border-2 bg-land p-3 text-center leading-tight font-semibold wrap-anywhere text-ink contrast-more:border-ink';

interface SeaProps extends Opening {
  layout: MapLayout;
  name: string | undefined;
  statusText: StatusText;
}

/**
 * Three columns, and everything stays in the flow of the page. So nothing lies on something else,
 * also with long names or larger letters.
 */
function Sea({ layout, name, statusText, ...opening }: SeaProps) {
  const { t } = useTranslation();
  const { before, arrived, islands } = layout;
  // A row where no island stands any more takes no room.
  const rows = [...new Set(islands.map(({ slot }) => rowOf(slot)))].sort((a, b) => a - b);
  return (
    <div id={MAP} className="relative min-w-[50rem] rounded-2xl bg-sea px-3 py-8">
      <SeaRoutes layout={layout} />
      <ul
        aria-label={t('map.title')}
        className="grid min-h-[30rem] grid-cols-[1fr_13rem_1fr] items-center gap-x-3 gap-y-8 xl:grid-cols-[1fr_20rem_1fr] @max-6xl/beside:grid-cols-[1fr_13rem_1fr]"
      >
        <li
          className="col-start-2 grid content-center gap-5"
          style={{ gridRow: `1 / span ${String(Math.max(1, rows.length))}` }}
        >
          <div
            id={OWN_ISLAND}
            tabIndex={-1}
            className={`${ISLAND} order-2 min-h-32 w-48 rounded-[46%_54%_55%_45%/50%_56%_44%_50%] border-act text-lg shadow-[0_0_0_11px_var(--sea2)]`}
          >
            <span className="line-clamp-3">{name ?? t('map.own')}</span>
            {name && <span className="text-sm font-normal">{t('map.own')}</span>}
          </div>
          <div className="order-1">
            <Boats
              boats={before}
              label={t('map.before')}
              isOwn
              statusText={statusText}
              {...opening}
            />
          </div>
          <div className="order-3">
            <Boats
              boats={arrived}
              label={t('map.arrived')}
              isOwn
              statusText={statusText}
              {...opening}
            />
          </div>
        </li>
        {islands.map((island) => (
          <Island
            key={island.id}
            island={island}
            row={rows.indexOf(rowOf(island.slot)) + 1}
            statusText={statusText}
            {...opening}
          />
        ))}
      </ul>
    </div>
  );
}

const rowOf = (slot: number) => Math.floor(slot / 2);

/** The boats that are at the Old Practice under its island, and those on their way beside it. */
function Island(props: Opening & { island: MapIsland; row: number; statusText: StatusText }) {
  const { island, row, statusText, ...opening } = props;
  const { t } = useTranslation();
  const { id, name, where, fullName, slot, there, between, count } = island;
  const isOpen = opening.open.boat === undefined && opening.open.island === id;
  const isLeft = slot % 2 === 0;
  return (
    <li
      className={`flex items-center justify-between gap-2 ${isLeft ? '' : 'flex-row-reverse'}`}
      style={{ gridRow: row, gridColumn: isLeft ? 1 : 3 }}
    >
      <div className="grid min-w-0 flex-1 gap-5">
        <Link
          id={islandId(id)}
          to={`/map/old-practice/${id}`}
          replace
          draggable={false}
          aria-current={isOpen ? 'true' : undefined}
          onClick={(event) => {
            if (isLetGoElsewhere(event)) {
              event.preventDefault();
            } else if (isPlainPress(event)) {
              opening.onOpen({ island: id });
            }
          }}
          className={`${ISLAND} min-h-24 w-36 rounded-[52%_48%_44%_56%/56%_46%_54%_44%] shadow-[0_0_0_11px_var(--sea2)] ${isOpen ? 'border-act ring-2 ring-act' : 'border-land2'}`}
        >
          <span className="line-clamp-2">{name}</span>
          {where && (
            <span className="text-sm font-normal">
              <span className="sr-only">, </span>
              {where}
            </span>
          )}
          <span className="sr-only">, {t('map.islandCount', { count })}</span>
        </Link>
        <Boats
          boats={there}
          label={t('map.there', { name: fullName })}
          statusText={statusText}
          {...opening}
        />
      </div>
      <div className="w-30 shrink-0 xl:w-36 @max-6xl/beside:w-30">
        <Boats
          boats={between}
          label={t('map.between', { name: fullName })}
          statusText={statusText}
          {...opening}
        />
      </div>
    </li>
  );
}
