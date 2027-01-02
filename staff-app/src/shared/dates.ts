/** Days, which are the same in every time zone. The server sends them as 1961-04-23. */

/** As it is usually written in Australia, such as 23/4/1961. Nothing for nothing. */
export function writtenDate(day: string): string {
  const [year = '', month = '', date = ''] = day.split('-');
  return date && `${String(Number(date))}/${String(Number(month))}/${year}`;
}

/** Such as "23 April 1961". */
export const longDate = (day: string, language: string): string =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString(language, { dateStyle: 'long', timeZone: 'UTC' });

/** Such as "Sunday, 23 April 1961". */
export const longDateWithWeekday = (day: string, language: string): string =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString(language, { dateStyle: 'full', timeZone: 'UTC' });

/** The same text for the same day, in each way that the server understands. */
export function dayOf(typed: string): string {
  const plain = typed
    .normalize('NFKC')
    .replace(/\p{Cf}/gu, '')
    .replace(/[\p{Z}\p{C}]+/gu, ' ')
    .trim();
  // One sign between two numbers, with or without a space at its sides.
  const parts = plain.replace(/ ?[/.\p{Pd}\u2212] ?/gu, ' ').split(' ');
  const [day = '', month = '', year = ''] = parts;
  const isDay = parts.length === 3 && /^\d{1,2} \d{1,2} \d{4}$/.test(parts.join(' '));
  return isDay ? `${year}-${month.padStart(2, '0')}-${day.padStart(2, '0')}` : plain;
}
