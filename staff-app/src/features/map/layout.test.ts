import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { keyOf, type OpenRequest } from '../../api/openRequests';
import { whatChanged } from './changes';
import { boatsTo, layOut, oldPracticesOf, placeIslands, placeOf, PLACES } from './layout';

const HARBOUR = { id: 'harbour', name: 'Harbour Medical', suburb: 'Nowra', state: 'NSW' } as const;
let number = 0;
const request = (more: Partial<OpenRequest> = {}): OpenRequest => {
  number++;
  return {
    ...{ id: `id-${String(number)}`, reference: `REF-${String(number)}`, patient: 'Zoë Invented' },
    ...{ oldPractice: HARBOUR, status: 'SENT', aboutToLeave: false, locked: false, onHold: false },
    needsAction: false,
    ...more,
  };
};
const slotsOf = (requests: OpenRequest[]) =>
  placeIslands(new Map(), oldPracticesOf(requests).map(keyOf));
const layoutOf = (requests: OpenRequest[], areHidden = false) =>
  layOut(requests, slotsOf(requests), areHidden);
/** Where each one is drawn, by its ID. */
function drawn(requests: OpenRequest[]) {
  const { before, arrived, islands } = layoutOf(requests);
  const ids = (boats: { request: OpenRequest }[]) => boats.map((boat) => boat.request.id);
  return {
    before: ids(before),
    arrived: ids(arrived),
    there: islands.flatMap(({ there }) => ids(there)),
    between: islands.flatMap(({ between }) => ids(between)),
  };
}

describe('the place of a boat', () => {
  /** The statuses that the server names in its API, so that none is only in the tests. */
  const document = JSON.parse(readFileSync('server/openapi/staff.json', 'utf8')) as {
    components: { schemas: Record<string, { enum?: string[] }> };
  };
  const all = document.components.schemas.Status?.enum ?? [];

  it('is decided for every status of the server that is open', () => {
    expect(all).toHaveLength(12);
    expect(Object.keys(PLACES).sort()).toEqual(
      all.filter((status) => !['COMPLETE', 'CLOSED'].includes(status)).sort(),
    );
  });

  it.each([
    ['WAITING_FOR_SIGNATURE', 'before'],
    ['NEW_FROM_WEBSITE', 'before'],
    ['READY_TO_SEND', 'before'],
    ['SENT', 'there'],
    ['OPENED', 'there'],
    ['CANNOT_UPLOAD', 'there'],
    ['REFUSED', 'there'],
    ['BEING_CHECKED', 'between'],
    ['RECEIVED', 'arrived'],
    ['NOT_COLLECTED', 'arrived'],
  ] as const)('is for %s: %s', (status, place) => {
    const one = request({ status });
    expect(placeOf(one)).toBe(place);
    expect(drawn([one])).toEqual({
      ...{ before: [], arrived: [], there: [], between: [] },
      [place]: [one.id],
    });
  });

  it('is at the own practice while sending can be undone', () => {
    expect(placeOf(request({ status: 'READY_TO_SEND', aboutToLeave: true }))).toBe('before');
  });

  it('is at the own practice for a status that only a later server knows', () => {
    const later = request();
    delete later.status;
    expect(placeOf(later)).toBe('before');
    expect(placeOf({ ...later, status: 'LATER' as never })).toBe('before');
  });
});

describe('the layout', () => {
  it('has each Request once, and an island for each Old Practice, also without a boat at it', () => {
    const statuses = Object.keys(PLACES) as (keyof typeof PLACES)[];
    const requests = Array.from({ length: 500 }, (_, index) =>
      request({
        status: statuses[index % statuses.length] ?? 'SENT',
        oldPractice: { ...HARBOUR, id: `old-${String(index % 40)}`, name: `Old ${String(index)}` },
      }),
    );
    const places = drawn(requests);
    expect(Object.values(places).flat().sort()).toEqual(requests.map(({ id }) => id).sort());
    expect(layoutOf(requests).islands).toHaveLength(40);

    const { islands, before } = layoutOf([request({ status: 'READY_TO_SEND' })]);
    expect(before).toHaveLength(1);
    expect(islands).toMatchObject([{ name: 'Harbour Medical', there: [], between: [] }]);
  });

  it('is empty without Requests', () => {
    expect(layoutOf([])).toEqual({ before: [], arrived: [], islands: [] });
  });

  it('sorts the islands by name, and keeps the order of the boats', () => {
    const [b, a, second] = [
      request({ oldPractice: { ...HARBOUR, id: 'b', name: 'Bay' } }),
      request({ oldPractice: { ...HARBOUR, id: 'a', name: 'alpine' } }),
      request({ oldPractice: { ...HARBOUR, id: 'b', name: 'Bay' } }),
    ];
    const { islands } = layoutOf([b, a, second]);
    expect(islands.map(({ name }) => name)).toEqual(['alpine', 'Bay']);
    expect(islands[1]?.there.map((boat) => boat.request.id)).toEqual([b.id, second.id]);
  });
});

describe('names that are the same', () => {
  const at = (id: string, more: object = {}) =>
    request({ patient: `Patient of ${id}`, oldPractice: { ...HARBOUR, id, ...more } });

  it('show the suburb, and the state only where it is needed', () => {
    const { islands } = layoutOf([
      at('1'),
      at('2', { name: ' HARBOUR  medical', suburb: 'Dubbo' }),
      at('3', { suburb: 'Richmond', state: 'NSW' }),
      at('4', { suburb: 'richmond', state: 'VIC' }),
      at('5', { name: 'Another' }),
    ]);
    expect(new Map(islands.map(({ id, where }) => [id, where]))).toEqual(
      new Map([
        ['5', undefined],
        ['2', 'Dubbo'],
        ['1', 'Nowra'],
        ['3', 'Richmond, NSW'],
        ['4', 'richmond, VIC'],
      ]),
    );
  });

  it('are read with the suburb on each boat too', () => {
    const { before } = layoutOf([
      { ...at('1'), status: 'READY_TO_SEND' },
      { ...at('2', { suburb: 'Dubbo' }), status: 'READY_TO_SEND' },
    ]);
    expect(before.map(({ oldPractice }) => oldPractice)).toEqual([
      'Harbour Medical, Nowra',
      'Harbour Medical, Dubbo',
    ]);
  });

  it('show the Reference of boats that would look the same', () => {
    const two = [request(), request({ patient: 'zoë  invented', status: 'BEING_CHECKED' })];
    const { islands } = layoutOf([...two, request({ patient: 'Mia Invented' })]);
    expect(islands[0]?.there.map(({ reference }) => reference)).toEqual([
      two[0]?.reference,
      undefined,
    ]);
    expect(islands[0]?.between[0]?.reference).toBe(two[1]?.reference);
  });

  it('show the References when nothing tells the Old Practices apart', () => {
    const all = [at('1'), at('2', { suburb: 'nowra' }), at('3', { suburb: 'Dubbo' })];
    const referencesOf = (areHidden: boolean) =>
      layoutOf(all, areHidden).islands.map(({ id, there }) => [id, there[0]?.reference]);
    expect(new Map(referencesOf(false) as [string, string | undefined][])).toEqual(
      new Map([
        ['1', all[0]?.reference],
        ['2', all[1]?.reference],
        ['3', undefined],
      ]),
    );
    expect(referencesOf(true).every(([, reference]) => reference === undefined)).toBe(true);
  });

  it('are read with suburb and state where they are the same', () => {
    const { islands } = layoutOf([at('1'), at('2', { suburb: 'Dubbo' }), at('3', { name: 'Bay' })]);
    expect(islands.map(({ fullName }) => fullName)).toEqual([
      'Bay',
      'Harbour Medical, Dubbo, NSW',
      'Harbour Medical, Nowra, NSW',
    ]);
  });

  it('are told apart by the Old Practice at the own island', () => {
    const ready = { status: 'READY_TO_SEND' } as const;
    const other = { ...HARBOUR, id: 'bay', name: 'Bay' };
    const apart = layoutOf([request(ready), request({ ...ready, oldPractice: other })]);
    expect(apart.before.map(({ reference }) => reference)).toEqual([undefined, undefined]);
    const same = [request(ready), request({ status: 'RECEIVED' })];
    const { before, arrived } = layoutOf(same);
    expect([before[0]?.reference, arrived[0]?.reference]).toEqual(
      same.map(({ reference }) => reference),
    );
  });
});

it('hidden names leave only References, each once', () => {
  const requests = [request(), request(), request({ status: 'READY_TO_SEND' })];
  const layout = layoutOf(requests, true);
  const boats = [...layout.before, ...(layout.islands[0]?.there ?? [])];
  expect(boats.map(({ name }) => name).sort()).toEqual(requests.map((one) => one.reference).sort());
  expect(boats.every(({ reference }) => reference === undefined)).toBe(true);
});

describe('the places of the islands', () => {
  it('stay, and a new one takes the first that is free', () => {
    const first = placeIslands(new Map(), ['a', 'b', 'c']);
    expect([...first]).toEqual([
      ['a', 0],
      ['b', 1],
      ['c', 2],
    ]);
    // Another one comes before them by name, and one goes.
    const second = placeIslands(first, ['aa', 'b', 'c']);
    expect(Object.fromEntries(second)).toEqual({ aa: 0, b: 1, c: 2 });
    const third = placeIslands(second, ['0', 'aa', 'c', 'd']);
    expect(Object.fromEntries(third)).toEqual({ aa: 0, c: 2, 0: 1, d: 3 });
    expect(placeIslands(second, [])).toEqual(new Map());
  });
});

describe('what a screen reader hears', () => {
  const [one, two] = [request(), request()];

  it('is one change in words', () => {
    const opened = { ...one, status: 'OPENED' as const };
    expect(whatChanged([one, two], [opened, two])).toEqual({ what: 'moved', request: opened });
    expect(whatChanged([one], [one, two])).toEqual({ what: 'new', request: two });
    expect(whatChanged([one, two], [two])).toEqual({ what: 'gone', request: one });
    for (const condition of ['aboutToLeave', 'locked', 'onHold', 'needsAction'] as const) {
      expect(whatChanged([one], [{ ...one, [condition]: true }])?.what).toBe('moved');
    }
  });

  it('is the number of several', () => {
    expect(whatChanged([one, two], [{ ...one, status: 'OPENED' }])).toEqual({
      ...{ what: 'many', count: 2 },
    });
  });

  it('is nothing when nothing happened', () => {
    expect(whatChanged([one, two], [two, { ...one, patient: 'Corrected' }])).toBeUndefined();
  });
});

describe('an Old Practice that a patient wrote', () => {
  const typed = (typedIn: string, name: string) => ({
    oldPractice: { id: 'made-by-a-browser', typedIn, name, suburb: 'Geelong' },
    status: 'NEW_FROM_WEBSITE' as const,
  });

  /** A browser makes the ID, so two forms can have the same one. */
  it('is another one on each form, also with the same ID', () => {
    const wharf = request(typed('form-a', 'Old Wharf Clinic'));
    const quay = request(typed('form-b', 'Old Quay Clinic'));
    const { islands, before } = layoutOf([wharf, quay]);
    expect(islands.map(({ id, name, count }) => [id, name, count])).toEqual([
      ['form-b_made-by-a-browser', 'Old Quay Clinic', 1],
      ['form-a_made-by-a-browser', 'Old Wharf Clinic', 1],
    ]);
    expect(before.map(({ oldPractice }) => oldPractice)).toEqual([
      'Old Wharf Clinic',
      'Old Quay Clinic',
    ]);
    const key = keyOf(quay.oldPractice);
    expect(boatsTo(key, [wharf, quay], false).map((boat) => boat.request.id)).toEqual([quay.id]);
  });

  it('has the same name as another one without a state between them', () => {
    const both = [typed('form-a', 'Old Wharf Clinic'), typed('form-b', 'Old Wharf Clinic')];
    const { islands, before } = layoutOf(both.map(request));
    expect(islands.map(({ fullName }) => fullName)).toEqual([
      'Old Wharf Clinic, Geelong',
      'Old Wharf Clinic, Geelong',
    ]);
    // Nothing else tells them apart.
    expect(before.every(({ reference }) => reference !== undefined)).toBe(true);
  });
});
