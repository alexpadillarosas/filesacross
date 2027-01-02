import { OUR_COLOUR } from '@filesacross/ui-tokens/practiceColour';
import { describe, expect, it } from 'vitest';
import { conflicts, merge, type DetailsForm } from './form';

const BEFORE: DetailsForm = {
  name: 'Invented Clinic',
  phone: '(02) 5550 1234',
  software: '',
  state: 'NSW',
  timeZone: 'Australia/Sydney',
  colour: OUR_COLOUR,
  palette: '',
};
const but = (changed: Partial<DetailsForm>): DetailsForm => ({ ...BEFORE, ...changed });

/** The same as before, written in another way. */
const SAME = but({
  name: ' Invented\u00a0 Clinic\u200b',
  phone: '+61 2 5550 1234',
  colour: OUR_COLOUR.slice(1).toUpperCase(),
});

describe('when somebody else saved first', () => {
  it('what this person changed stays, and the rest is as saved', () => {
    const typed = but({ software: 'Mine', state: '' });
    const theirs = but({ software: 'Theirs', name: 'Newer Clinic', timeZone: '' });
    expect(merge(typed, BEFORE, theirs)).toEqual({ ...theirs, software: 'Mine', state: '' });
  });

  it('something that was only written in another way is no change', () => {
    const theirs = but({ name: 'Newer Clinic', phone: '0491 570 006', colour: '' });
    expect(merge(SAME, BEFORE, theirs)).toEqual(theirs);
    expect(conflicts(SAME, BEFORE, theirs)).toEqual([]);
    expect(conflicts(theirs, BEFORE, SAME)).toEqual([]);
  });

  it('the same change by both is no conflict, however it is written', () => {
    const theirs = but({ phone: '0491 570 006', software: 'New Software', state: 'VIC' });
    const typed = but({ phone: '+61 491 570 006', software: 'New  Software ', state: 'VIC' });
    expect(conflicts(typed, BEFORE, theirs)).toEqual([]);
  });

  it('different changes of a field are a conflict, also when one emptied it', () => {
    const theirs = but({
      phone: '',
      software: 'Theirs',
      state: 'VIC',
      name: 'Newer Clinic',
      palette: 'mango',
    });
    const typed = but({
      phone: '0491 570 006',
      software: 'Mine',
      state: 'QLD',
      colour: '',
      palette: 'sea',
    });
    expect(conflicts(typed, BEFORE, theirs)).toEqual(['phone', 'software', 'state', 'palette']);
  });
});
