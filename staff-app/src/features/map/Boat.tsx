import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { keyOf, type OpenRequest } from '../../api/openRequests';
import { isLetGoElsewhere, isPlainPress } from '../../shared/plainPress';
import type { MapBoat } from './layout';
import type { OnMap } from './look';
import { PaperBoat } from './PaperBoat';

export type StatusText = (request: OpenRequest) => string;

/** What is open beside the Map, and what a press opens. */
export interface Opening {
  open: OnMap;
  onOpen: (place: OnMap) => void;
}

interface BoatsProps extends Opening {
  boats: MapBoat[];
  /** What this place is, for a screen reader. */
  label: string;
  /** At the own practice, each boat also says where it goes or comes from. */
  isOwn?: boolean;
  statusText: StatusText;
}

/** All boats of one place, side by side as long as there is room. */
export function Boats(props: BoatsProps) {
  const { boats, label, isOwn = false, ...rest } = props;
  if (boats.length === 0) {
    return null;
  }
  return (
    <ul aria-label={label} className="flex flex-wrap items-start justify-center gap-x-2 gap-y-3">
      {boats.map((boat) => (
        <Boat key={boat.request.id} boat={boat} isOwn={isOwn} {...rest} />
      ))}
    </ul>
  );
}

function Boat(props: Opening & { boat: MapBoat; isOwn: boolean; statusText: StatusText }) {
  const { boat, isOwn, statusText, open, onOpen } = props;
  const parts = usePartsOf(statusText)(boat);
  const { request, place } = boat;
  const isOpen = open.boat === request.id;
  return (
    <li
      data-boat={request.id}
      data-request={request.id}
      data-place={place}
      data-island={keyOf(request.oldPractice)}
      className="relative z-10 w-36 max-w-full"
    >
      <Link
        to={`/map/${request.id}`}
        // Going back leaves the Map in one step, whatever was open beside it.
        replace
        aria-current={isOpen ? 'true' : undefined}
        onClick={(event) => {
          if (isLetGoElsewhere(event)) {
            event.preventDefault();
          } else if (isPlainPress(event)) {
            onOpen({ boat: request.id, island: keyOf(request.oldPractice) });
          }
        }}
        // Nothing on the Map can be dragged. A browser would drag a link.
        draggable={false}
        className="block rounded-xl text-center text-sm leading-snug"
      >
        <PaperBoat />
        <span
          className={`block rounded-lg border bg-paper px-2 py-1 contrast-more:border-ink ${isOpen ? 'border-act ring-2 ring-act' : 'border-paper'}`}
        >
          {parts.map(({ kind, text }, index) => (
            // At its own island, everybody sees which Old Practice it is.
            <span key={kind} className={kind === 'oldPractice' && !isOwn ? 'sr-only' : LOOKS[kind]}>
              {text}
              {index < parts.length - 1 && <span className="sr-only">, </span>}
            </span>
          ))}
        </span>
      </Link>
    </li>
  );
}

/** A name that is cut off after two lines is still read as a whole. */
const LOOKS = {
  name: 'line-clamp-2 font-semibold wrap-anywhere text-ink',
  oldPractice: 'line-clamp-2 wrap-anywhere text-soft',
  reference: 'block text-soft',
  status: 'block text-ink',
  aboutToLeave: 'block text-ink',
  locked: 'block text-need',
  onHold: 'block text-need',
  needsAction: 'block font-bold text-need',
};

interface PartOfBoat {
  kind: keyof typeof LOOKS;
  text: string;
}

function usePartsOf(statusText: StatusText) {
  const { t } = useTranslation();
  return ({ request, name, oldPractice, reference }: MapBoat): PartOfBoat[] => [
    { kind: 'name', text: name },
    { kind: 'oldPractice', text: oldPractice },
    ...(reference ? [{ kind: 'reference', text: reference } as const] : []),
    { kind: 'status', text: statusText(request) },
    ...(request.aboutToLeave
      ? [{ kind: 'aboutToLeave', text: t('requests.aboutToLeave') } as const]
      : []),
    ...(request.locked ? [{ kind: 'locked', text: t('requests.linkLocked') } as const] : []),
    ...(request.onHold ? [{ kind: 'onHold', text: t('requests.onHold') } as const] : []),
    ...(request.needsAction
      ? [{ kind: 'needsAction', text: t('requests.needsYou') } as const]
      : []),
  ];
}

/** Everything about a boat in one line, as its link is read too. */
export function useBoatText(statusText: StatusText) {
  const partsOf = usePartsOf(statusText);
  return (boat: MapBoat) =>
    partsOf(boat)
      .map(({ text }) => text)
      .join(', ');
}
