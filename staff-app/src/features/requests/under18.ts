/**
 * Whether somebody hasn't had their eighteenth birthday yet, as the server counts it: whoever was born
 * on 29 February has it on 1 March when there is no such day.
 *
 * @param born such as 1961-04-23. Anything that is no day before today says no
 * @param timeZone of the practice
 */
export function isUnder18(born: string, timeZone: string | undefined): boolean {
  const today = dayIn(new Date(), timeZone);
  if (!/^\d{4}-\d{2}-\d{2}$/.test(born) || dayAfter(born, 0) !== born || born > today) {
    return false;
  }
  return today < dayAfter(born, 18);
}

/** The same day so many years later, or the next one. */
function dayAfter(day: string, years: number): string {
  const moment = new Date(`${day}T00:00:00Z`);
  if (Number.isNaN(moment.getTime())) {
    return '';
  }
  moment.setUTCFullYear(moment.getUTCFullYear() + years);
  return moment.toISOString().slice(0, 10);
}

function dayIn(moment: Date, timeZone: string | undefined): string {
  const parts = new Intl.DateTimeFormat('en-AU', {
    ...{ year: 'numeric', month: '2-digit', day: '2-digit', timeZone },
  }).formatToParts(moment);
  const of = (type: string) => parts.find((one) => one.type === type)?.value ?? '';
  return `${of('year')}-${of('month')}-${of('day')}`;
}
