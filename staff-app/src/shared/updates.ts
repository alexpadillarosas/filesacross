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
  /** How often something on this page changed what the server has. */
  changes: number;
  /** Everything on the page asks at once, also while it is stopped, and nothing is said about it. */
  tellChanged: () => void;
}

const nothing = () => undefined;

export const Updates = createContext<Updates>({
  ...{ isPaused: false, pause: nothing },
  ...{ checks: 0, check: nothing, answers: 0, onChecked: nothing },
  ...{ changes: 0, tellChanged: nothing },
});
