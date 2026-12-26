import { useState } from 'react';
import type {
  PracticeAdmin,
  PracticeChecks,
  RecordedCheck,
  WrongCheck,
} from '../../api/practiceChecks';

export interface CheckFormProps<T> {
  now: PracticeChecks;
  /** The one to correct. */
  check: RecordedCheck | undefined;
  wrong: WrongCheck[];
  busy: boolean;
  onSend: (typed: T) => void;
}

export const personLabel = ({ name, email }: PracticeAdmin) => (name ? `${name}, ${email}` : email);

/**
 * Ticks that confirm something about what the page shows: the details, and what was recorded of this
 * check. When either changes, nothing is confirmed any more, while everything that was typed stays.
 */
export function useTicks<T extends string>(now: PracticeChecks, check: RecordedCheck | undefined) {
  const about = `${now.version} ${check?.timesRecorded ?? 0}`;
  const [ticks, setTicks] = useState<{ about: string; ticked: T[] }>({ about, ticked: [] });
  const ticked = ticks.about === about ? ticks.ticked : [];
  return {
    isTicked: (one: T) => ticked.includes(one),
    tick: (one: T, checked: boolean) => {
      const others = ticked.filter((other) => other !== one);
      setTicks({ about, ticked: checked ? [...others, one] : others });
    },
  };
}
