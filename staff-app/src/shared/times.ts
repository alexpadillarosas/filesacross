import { createContext } from 'react';

/** Of the practice, for every time on the screens. Without one, the computer's own is used. */
export const TimeZone = createContext<string | undefined>(undefined);

type Moment = Date | string;

const MINUTE = 60_000;
/** The next full minute, so that nobody comes back a little too early. */
export const roundedUp = (moment: string) =>
  new Date(Math.ceil(new Date(moment).getTime() / MINUTE) * MINUTE);

/** Such as "3:05 pm". */
export const timeOf = (moment: Moment, language: string, timeZone: string | undefined): string =>
  new Date(moment).toLocaleTimeString(language, { hour: 'numeric', minute: '2-digit', timeZone });

/** Such as "24 December 2026". */
export const dateOf = (moment: Moment, language: string, timeZone: string | undefined): string =>
  new Date(moment).toLocaleDateString(language, { dateStyle: 'long', timeZone });
