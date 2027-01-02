const MINUTE = 60_000;

/**
 * Such as "2:35 pm", by the clock of whoever reads it. It is never more than some hours away. Seconds
 * aren't shown, so it is the next full minute: before that, it could still be too early.
 */
export const timeOf = (moment: string) =>
  new Intl.DateTimeFormat('en-AU', { hour: 'numeric', minute: '2-digit' }).format(
    Math.ceil(Date.parse(moment) / MINUTE) * MINUTE,
  );

/** The same with its day, such as "2:35 pm on Friday 25 December", unless that is today. */
export function momentOf(moment: string) {
  const day = (date: Date) =>
    new Intl.DateTimeFormat('en-AU', { weekday: 'long', day: 'numeric', month: 'long' })
      .format(date)
      .replace(',', '');
  const its = new Date(Math.ceil(Date.parse(moment) / MINUTE) * MINUTE);
  return its.toDateString() === new Date().toDateString()
    ? timeOf(moment)
    : `${timeOf(moment)} on ${day(its)}`;
}

/** Its day alone, such as "25 December 2026", by the same clock. */
export const dateOf = (moment: string) =>
  new Intl.DateTimeFormat('en-AU', { dateStyle: 'long' }).format(Date.parse(moment));
