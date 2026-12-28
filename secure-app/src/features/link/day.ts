/** Such as "23 April 1961", for 1961-04-23. A day is the same everywhere, so no time zone counts. */
export const dayOf = (date: string) =>
  new Intl.DateTimeFormat('en-AU', { dateStyle: 'long', timeZone: 'UTC' }).format(
    Date.parse(`${date}T00:00:00Z`),
  );
