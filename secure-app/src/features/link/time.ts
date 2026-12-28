const MINUTE = 60_000;

/**
 * Such as "2:35 pm", by the clock of whoever reads it. It is never more than some hours away. Seconds
 * aren't shown, so it is the next full minute: before that, it could still be too early.
 */
export const timeOf = (moment: string) =>
  new Intl.DateTimeFormat('en-AU', { hour: 'numeric', minute: '2-digit' }).format(
    Math.ceil(Date.parse(moment) / MINUTE) * MINUTE,
  );
