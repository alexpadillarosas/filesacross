import { createContext } from 'react';

/** What the bar on every screen says while the Super Admin acts in a practice. */
export interface HelpingIn {
  /** Of the practice. */
  name: string;
  /** Whether it is over, and only what was typed is still there. */
  isOver: boolean;
  onLeft: () => void;
}

export const Helping = createContext<HelpingIn | undefined>(undefined);
