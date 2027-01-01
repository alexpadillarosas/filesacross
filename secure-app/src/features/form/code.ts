/** The token of a form has a name of its own, because other links bring something else here. */
const CODE = '#form=';
/** The one in an email, which waits for a date of birth. */
const EMAILED = '#sign=';

export type Taken = { code: string } | { link: string } | undefined;

/**
 * What the address opens, or undefined. It is removed at once, so that neither the history nor a
 * copied address holds it.
 */
export function takeCode(): Taken {
  const { hash, pathname, search } = window.location;
  if (!hash.startsWith(CODE) && !hash.startsWith(EMAILED)) {
    return undefined;
  }
  window.history.replaceState(null, '', pathname + search);
  return hash.startsWith(CODE)
    ? { code: hash.slice(CODE.length) }
    : { link: hash.slice(EMAILED.length) };
}
