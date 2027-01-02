/** The digits that are dialled within Australia, however they were typed. The server checks them. */
export function phoneDigits(typed: string): string {
  const plain = typed.normalize('NFKC').replace(/[\s\p{Z}\p{C}()./\p{Pd}\u2212]/gu, '');
  const [, zero, rest] = /^(?:\+|0011|00)61(0?)(\d+)$/.exec(plain) ?? [];
  if (rest === undefined) {
    return plain;
  }
  return rest.startsWith('1') && !zero ? rest : `0${rest}`;
}

/**
 * As an Australian number is usually written, such as (02) 5550 1234 or 0491 570 006. Empty for an
 * Old Practice that isn't in the Directory, because nobody knows its number.
 */
export const groupPhone = (digits: string | undefined = ''): string =>
  digits
    .replace(/^(0[2378])(\d{4})(\d{4})$/, '($1) $2 $3')
    .replace(/^(0[45]\d\d|1[38]00)(\d{3})(\d{3})$/, '$1 $2 $3')
    .replace(/^(13)(\d\d)(\d\d)$/, '$1 $2 $3');
