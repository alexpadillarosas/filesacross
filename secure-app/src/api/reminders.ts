import { TooManyCalls } from './calls';
import { api } from './client';
import type { components } from './generated/visitor';

type Schemas = components['schemas'];

/** The days between which one can be chosen, and the one that was. */
export type ChosenReminder = Schemas['ChosenReminder'];

/** Why it can't be this day, and which days are possible. */
export type WrongReminderDay = Pick<Schemas['ReminderDayProblem'], 'why' | 'first' | 'last'>;

export type ReminderResult =
  /** It was kept, now or since before. */
  | { result: 'done'; reminder: ChosenReminder }
  /** The link isn't open in this browser any more. */
  | { result: 'closed' }
  /** Nobody can choose a day now. */
  | { result: 'changed' }
  | { result: 'wrong'; day: WrongReminderDay }
  /** It was chosen too often. */
  | { result: 'limit'; nextAt: string };

/**
 * One email with the link leaves on this day, or on the next weekday. The same day can be sent again
 * after an answer that was lost. Rejects when the server didn't decide, with {@link TooManyCalls}
 * when it says so.
 *
 * @param day as it was typed
 */
export async function chooseReminder(link: string, day: string): Promise<ReminderResult> {
  const { data, error, response } = await api.POST('/api/visitor/links/{link}/reminder', {
    params: { path: { link } },
    body: { day },
    signal: AbortSignal.timeout(20_000),
  });
  if (data) {
    return { result: 'done', reminder: data };
  }
  switch (error.code) {
    case 'not-signed-in':
      return { result: 'closed' };
    case 'request-changed':
      return { result: 'changed' };
    case 'day-wrong':
      if ('why' in error) {
        const { why, first, last } = error;
        return { result: 'wrong', day: { why, first, last } };
      }
      throw new Error('No useful answer');
    case 'date-limit':
      if ('nextAt' in error && error.nextAt && !Number.isNaN(Date.parse(error.nextAt))) {
        return { result: 'limit', nextAt: error.nextAt };
      }
      throw new Error('No useful answer');
    case 'too-many-calls':
      throw new TooManyCalls(response);
    default:
      throw new Error('No useful answer');
  }
}
