import type { EmailState } from '../../api/people';

const PROBLEMS: (EmailState | undefined)[] = [
  'TRYING_AGAIN',
  'DELAYED',
  'RETURNED',
  'NO_MAILBOX',
  'COMPLAINT',
  'FAILED',
];

/** Whether the Super Admin should look at it. */
export const isProblem = (state: EmailState | undefined) => PROBLEMS.includes(state);
