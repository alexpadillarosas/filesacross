import { keyOf, type OpenRequest } from '../../api/openRequests';

/**
 * Where a boat is: at the own practice before it is sent, at the Old Practice, between them, or back
 * at the own practice.
 */
export type Place = 'before' | 'there' | 'between' | 'arrived';

type OpenStatus = Exclude<NonNullable<OpenRequest['status']>, 'COMPLETE' | 'CLOSED'>;

/** A status that the server has and that isn't here doesn't compile. */
export const PLACES: Record<OpenStatus, Place> = {
  WAITING_FOR_SIGNATURE: 'before',
  NEW_FROM_WEBSITE: 'before',
  READY_TO_SEND: 'before',
  SENT: 'there',
  OPENED: 'there',
  CANNOT_UPLOAD: 'there',
  REFUSED: 'there',
  BEING_CHECKED: 'between',
  RECEIVED: 'arrived',
  NOT_COLLECTED: 'arrived',
};

/** One that only a later server knows stays at the own practice, where somebody can look at it. */
export function placeOf({ status }: OpenRequest): Place {
  const places: Partial<Record<string, Place>> = PLACES;
  return places[status ?? ''] ?? 'before';
}

export interface MapBoat {
  request: OpenRequest;
  place: Place;
  /** The Patient, or the Reference while names are hidden. */
  name: string;
  /** With its suburb when another one on the Map has the same name. */
  oldPractice: string;
  /** Only when another boat at the same island would look the same. */
  reference?: string;
}

export interface MapIsland {
  /** Of {@link keyOf}. */
  id: string;
  name: string;
  /** The suburb, and the state too, but only when another island needs them to be told apart. */
  where?: string;
  /** How a screen reader says it: with suburb and state when another one has the same name. */
  fullName: string;
  /** Of all open Requests to it, also those at the own practice. */
  count: number;
  /** Its number in the order of the places around the middle. */
  slot: number;
  there: MapBoat[];
  between: MapBoat[];
}

/**
 * Each list is one place. When more are there than fit, a place becomes a stack (Story 8.5), so
 * nothing outside of a place may count on seeing every boat.
 */
export interface MapLayout {
  before: MapBoat[];
  arrived: MapBoat[];
  /** By name. */
  islands: MapIsland[];
}

/** The place of each island, by its ID. */
export type Slots = ReadonlyMap<string, number>;

/** As people compare names: without capitals, and whatever the spaces are. */
const plain = (text: string) =>
  text.normalize('NFKC').toLocaleLowerCase('en-AU').split(/\s+/).filter(Boolean).join(' ');

/** How often each of them is there. */
function countOf(texts: string[]) {
  const counts = new Map<string, number>();
  for (const text of texts) {
    counts.set(text, (counts.get(text) ?? 0) + 1);
  }
  return (text: string) => counts.get(text) ?? 0;
}

type OldPractice = OpenRequest['oldPractice'];

/** Each Old Practice once, by name. */
export function oldPracticesOf(requests: OpenRequest[]): OldPractice[] {
  const byKey = new Map(requests.map(({ oldPractice }) => [keyOf(oldPractice), oldPractice]));
  return [...byKey.values()].sort(
    (one, other) =>
      one.name.localeCompare(other.name, 'en-AU') ||
      one.suburb.localeCompare(other.suburb, 'en-AU') ||
      (one.state ?? '').localeCompare(other.state ?? '') ||
      keyOf(one).localeCompare(keyOf(other)),
  );
}

/**
 * The place of each island around the middle. Whoever has one keeps it, and a new one takes the
 * first that is free, so that nobody has to look for an island again.
 *
 * @param before the places so far
 * @param ids of the islands that are there now
 */
export function placeIslands(before: Slots, ids: string[]): Slots {
  const places = new Map<string, number>();
  for (const id of ids) {
    const place = before.get(id);
    if (place !== undefined) {
      places.set(id, place);
    }
  }
  const taken = new Set(places.values());
  let next = 0;
  for (const id of ids) {
    if (!places.has(id)) {
      while (taken.has(next)) {
        next++;
      }
      taken.add(next);
      places.set(id, next);
    }
  }
  return places;
}

/**
 * Everything on the Map and where it is. It asks nothing and measures nothing.
 *
 * @param slots of {@link placeIslands}
 */
export function layOut(requests: OpenRequest[], slots: Slots, areNamesHidden: boolean): MapLayout {
  const all = oldPracticesOf(requests);
  const sameName = countOf(all.map(({ name }) => plain(name)));
  const nameAndSuburb = ({ name, suburb }: OldPractice) => `${plain(name)}\n${plain(suburb)}`;
  const sameSuburb = countOf(all.map(nameAndSuburb));
  /** One that a patient typed has no state. */
  const suburbAndState = ({ suburb, state }: OldPractice) =>
    state ? `${suburb}, ${state}` : suburb;
  const whereOf = (one: OldPractice) => {
    if (sameName(plain(one.name)) < 2) {
      return undefined;
    }
    return sameSuburb(nameAndSuburb(one)) < 2 ? one.suburb : suburbAndState(one);
  };

  const everything = (one: OldPractice) => `${nameAndSuburb(one)}\n${one.state ?? ''}`;
  /** Nothing tells these apart. */
  const sameEverything = countOf(all.map(everything));

  const boats = requests.map((request): MapBoat => {
    const { oldPractice, patient, reference } = request;
    const where = whereOf(oldPractice);
    return {
      request,
      place: placeOf(request),
      name: areNamesHidden ? reference : patient,
      oldPractice: where ? `${oldPractice.name}, ${where}` : oldPractice.name,
    };
  });
  const isOwn = ({ place }: MapBoat) => place === 'before' || place === 'arrived';
  // What the label says, at the island where it stands. The own one also names the Old Practice.
  const label = (boat: MapBoat) =>
    isOwn(boat)
      ? `\n${plain(boat.name)}\n${plain(boat.oldPractice)}`
      : `${keyOf(boat.request.oldPractice)}\n${plain(boat.name)}`;
  const sameLabel = countOf(boats.map(label));
  const labelled = boats.map((boat) =>
    !areNamesHidden &&
    (sameLabel(label(boat)) > 1 || sameEverything(everything(boat.request.oldPractice)) > 1)
      ? { ...boat, reference: boat.request.reference }
      : boat,
  );
  const toEach = countOf(requests.map(({ oldPractice }) => keyOf(oldPractice)));
  const at = (place: Place, island?: string) =>
    labelled.filter(
      (boat) =>
        boat.place === place &&
        (island === undefined || keyOf(boat.request.oldPractice) === island),
    );

  return {
    before: at('before'),
    arrived: at('arrived'),
    islands: all.map((one, index) => {
      const where = whereOf(one);
      const key = keyOf(one);
      return {
        id: key,
        name: one.name,
        ...(where && { where }),
        fullName: where ? `${one.name}, ${suburbAndState(one)}` : one.name,
        count: toEach(key),
        slot: slots.get(key) ?? index,
        there: at('there', key),
        between: at('between', key),
      };
    }),
  };
}

/** Every boat of one Old Practice, wherever it is, in the order of the server. */
export function boatsTo(
  oldPractice: string,
  requests: OpenRequest[],
  areNamesHidden: boolean,
): MapBoat[] {
  const own = requests.filter((request) => keyOf(request.oldPractice) === oldPractice);
  const { before, arrived, islands } = layOut(own, new Map(), areNamesHidden);
  const boats = [
    ...before,
    ...arrived,
    ...islands.flatMap((one) => [...one.there, ...one.between]),
  ];
  const byId = new Map(boats.map((boat) => [boat.request.id, boat]));
  return own.flatMap(({ id }) => {
    const boat = byId.get(id);
    return boat ? [boat] : [];
  });
}
