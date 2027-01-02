import { describe, expect, it } from 'vitest';
import type { OldPractice } from '../../api/directory';
import type { SigningPack } from '../../api/requests';
import {
  conflicts,
  emptyForm,
  formAgain,
  formForAnother,
  formOf,
  isAboutOthers,
  merge,
  otherName,
  type RequestForm,
  withStaying,
} from './form';

const old = (id: string): OldPractice => ({
  id,
  name: `Invented ${id}`,
  suburb: 'Nowra',
  state: 'NSW',
  phone: '0255501234',
  listing: 'https://listing.example/a',
  emailState: 'NOT_CONFIRMED',
});
const PACK: SigningPack = {
  id: 'pack',
  version: 1,
  state: 'WAITING_FOR_SIGNATURE',
  name: 'Zoë Invented',
  dateOfBirth: '1961-04-03',
  phone: '0491570006',
  someoneElseSigns: false,
  canCheckPatient: true,
  notBelieved: false,
  missing: [],
  requests: [
    { id: '1', reference: '222-222', status: 'WAITING_FOR_SIGNATURE', oldPractice: old('a') },
    { id: '2', reference: '333-333', status: 'CLOSED', oldPractice: old('b') },
  ],
};
const BEFORE = formOf(PACK);
const ids = (form: RequestForm) => form.oldPractices.map(({ id }) => id);

describe('the form of a Request', () => {
  it('shows what is saved, without what was closed', () => {
    expect(BEFORE).toEqual({
      ...emptyForm([old('a')]),
      name: 'Zoë Invented',
      dateOfBirth: '3/4/1961',
      phone: '0491 570 006',
    });
  });

  it('begins again with everything that was open, or with all when nothing is', () => {
    const [first, second] = PACK.requests;
    if (!first || !second) {
      throw new Error('Both are there');
    }
    const complete = { ...first, status: 'COMPLETE' as const };
    expect(ids(formOf({ ...PACK, requests: [complete, second] }))).toEqual([]);
    expect(ids(formAgain({ ...PACK, state: 'SIGNED' }))).toEqual(['a']);
    const twice = { ...second, id: '3', oldPractice: old('a') };
    expect(
      ids(formAgain({ ...PACK, state: 'ENDED', requests: [complete, second, twice] })),
    ).toEqual(['a', 'b']);
  });

  it('is corrected only for what was signed and not sent', () => {
    const [first] = PACK.requests;
    const status = (id: string, now: 'READY_TO_SEND' | 'SENT' | 'COMPLETE' | 'CLOSED') => ({
      ...{ id, reference: '444-444', status: now, oldPractice: old(id) },
    });
    const requests = [
      ...(first ? [{ ...first, status: 'READY_TO_SEND' as const }] : []),
      ...[status('sent', 'SENT'), status('complete', 'COMPLETE'), status('closed', 'CLOSED')],
    ];
    expect(ids(formAgain({ ...PACK, state: 'SIGNED', requests }))).toEqual(['a']);
  });

  it('never begins again with one that refused', () => {
    const [first] = PACK.requests;
    const requests = first ? [{ ...first, status: 'REFUSED' as const }] : [];
    expect(ids(formAgain({ ...PACK, state: 'SIGNED', requests }))).toEqual([]);
    expect(formForAnother({ ...PACK, state: 'SIGNED', requests }, [])).toEqual({
      ...BEFORE,
      oldPractices: [],
    });
  });

  it('asks the same one once more where somebody came from, unless it was rejected', () => {
    const forSame = (rejected: boolean) =>
      ids(formForAnother({ ...PACK, state: 'SIGNED' }, [{ ...old('b'), rejected }]));
    expect(forSame(false)).toEqual(['b']);
    expect(forSame(true)).toEqual([]);
  });

  it('keeps what this person changed, and takes the rest from the server', () => {
    const typed = {
      ...BEFORE,
      name: 'Zoë Typed',
      dateOfBirth: '03.04.1961',
      someoneElseSigns: true,
    };
    const now = { ...BEFORE, dateOfBirth: '4/4/1961', email: 'zoe@patient.example' };
    expect(merge(typed, BEFORE, now)).toEqual({
      ...now,
      name: 'Zoë Typed',
      someoneElseSigns: true,
    });
    expect(conflicts(typed, BEFORE, now)).toEqual([]);
  });

  it('says where both changed the same', () => {
    const typed = { ...BEFORE, phone: '02 5550 1234', email: 'A@patient.example' };
    const now = { ...BEFORE, phone: '02 5550 9999', email: 'a@patient.example' };
    expect(conflicts(typed, BEFORE, now)).toEqual(['phone']);
    expect(merge(typed, BEFORE, now).phone).toBe('02 5550 1234');
  });

  it('keeps the Old Practices that either of them added, and none that either removed', () => {
    const before = { ...BEFORE, oldPractices: [old('a'), old('b'), old('c')] };
    const typed = { ...before, oldPractices: [old('b'), old('c'), old('mine'), old('both')] };
    const now = { ...before, oldPractices: [old('a'), old('b'), old('both'), old('theirs')] };
    expect(ids(merge(typed, before, now))).toEqual(['b', 'both', 'theirs', 'mine']);
  });

  it('takes the entry that stays in the place of one that was merged, once', () => {
    const merged = { ...old('a'), sameAs: 'c' };
    const names = (all: OldPractice[]) => all.map(({ id }) => id);
    expect(names(withStaying([merged, old('b')], merged, old('c')))).toEqual(['c', 'b']);
    expect(names(withStaying([merged, old('c')], merged, old('c')))).toEqual(['c']);
    expect(otherName(merged, [merged, old('b')])).toBeUndefined();
    expect(otherName(merged, [merged, old('c')])).toEqual(old('c'));
    expect(otherName(old('b'), [merged, old('b')])).toBeUndefined();
    // Neither of these two is the one that stays.
    const second = { ...old('b'), sameAs: 'c' };
    expect(otherName(merged, [merged, second])).toEqual(second);
  });

  it('begins again without one that was not accepted, and with a clinic once', () => {
    const request = (id: string, oldPractice: OldPractice) => ({
      ...{ id, reference: '444-444', status: 'WAITING_FOR_SIGNATURE' as const, oldPractice },
    });
    const requests = [
      request('1', { ...old('a'), rejected: true }),
      request('2', { ...old('b'), sameAs: 'c' }),
      request('3', old('c')),
      request('4', { ...old('d'), sameAs: 'e' }),
      request('5', { ...old('f'), sameAs: 'e' }),
    ];
    expect(ids(formAgain({ ...PACK, state: 'SIGNED', requests }))).toEqual(['c', 'd']);
  });

  it('knows what a warning about the same Patient depends on', () => {
    expect(isAboutOthers(BEFORE, { ...BEFORE, email: 'a@patient.example' })).toBe(false);
    expect(isAboutOthers(BEFORE, { ...BEFORE, dateOfBirth: '03/04/1961' })).toBe(false);
    expect(isAboutOthers(BEFORE, { ...BEFORE, name: 'Zara' })).toBe(true);
    expect(isAboutOthers(BEFORE, { ...BEFORE, previousName: 'Zara' })).toBe(true);
    expect(isAboutOthers(BEFORE, { ...BEFORE, oldPractices: [] })).toBe(true);
    expect(isAboutOthers({ ...BEFORE, oldPractices: [] }, BEFORE)).toBe(true);
  });
});
