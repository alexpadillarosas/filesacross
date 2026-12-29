import { createContext } from 'react';

/** For everything on a page that asks the server again and again. */
interface Updates {
  /** Somebody wants to read in peace, as long as they stay on this page. */
  isPaused: boolean;
  pause: (isPaused: boolean) => void;
  /** How often "Check now" was pressed. */
  checks: number;
  check: () => void;
  /** How often such a check had an answer. */
  answers: number;
  onChecked: () => void;
}

const nothing = () => undefined;

export const Updates = createContext<Updates>({
  ...{ isPaused: false, pause: nothing },
  ...{ checks: 0, check: nothing, answers: 0, onChecked: nothing },
});
