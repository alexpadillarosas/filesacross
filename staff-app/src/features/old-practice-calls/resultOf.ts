import type { OldPracticeCall } from '../../api/oldPracticeCalls';

/**
 * What became of a call. One that isn't used can still have had the right address, and the confirmed
 * one is known to every practice. It never says who confirmed that one, or when.
 */
export function resultOf({ state, email, oldPractice }: OldPracticeCall) {
  if (state === 'CONFIRMED' && oldPractice.email !== undefined && oldPractice.email !== email) {
    return 'NEW_ADDRESS';
  }
  if (state !== 'OVERTAKEN') {
    return state;
  }
  if (oldPractice.emailState !== 'CONFIRMED') {
    return 'REPLACED';
  }
  return oldPractice.email === email ? 'SAME_ADDRESS' : 'OTHER_ADDRESS';
}
