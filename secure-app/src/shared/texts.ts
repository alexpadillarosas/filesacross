/** A date such as 1961-04-23 as people write it: 23 April 1961. */
export const longDate = (date: string, language: string): string =>
  new Intl.DateTimeFormat(language, { dateStyle: 'long', timeZone: 'UTC' }).format(new Date(date));

/** As an Australian number is usually written, such as (02) 5550 1234 or 0491 570 006. */
export const groupPhone = (digits: string): string =>
  digits
    .replace(/^(0[2378])(\d{4})(\d{4})$/, '($1) $2 $3')
    .replace(/^(0[45]\d\d|1[38]00)(\d{3})(\d{3})$/, '$1 $2 $3')
    .replace(/^(13)(\d\d)(\d\d)$/, '$1 $2 $3');
