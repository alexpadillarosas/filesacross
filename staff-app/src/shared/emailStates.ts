import type { EmailState } from '../api/people';

const PROBLEMS: (EmailState | undefined)[] = [
  'TRYING_AGAIN',
  'DELAYED',
  'NOT_TRIED',
  'RETURNED',
  'NO_MAILBOX',
  'COMPLAINT',
  'FAILED',
];

const HOPELESS: (EmailState | undefined)[] = ['NO_MAILBOX', 'COMPLAINT'];

/** Whether another email to the same address makes no sense. */
export const isHopeless = (state: EmailState | undefined) => HOPELESS.includes(state);

/** Whether the Super Admin should look at it. */
export const isProblem = (state: EmailState | undefined) => PROBLEMS.includes(state);
