import { createContext } from 'react';

/** The name of the practice that the Super Admin acts in, while the bar is on every screen. */
export const Helping = createContext<string | undefined>(undefined);

/** The message of the bar. */
export const HELP_MESSAGE = 'help-message';
