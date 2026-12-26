/** The token of a form has a name of its own, because other links bring something else here. */
const NAME = '#form=';

/**
 * The code in the address, or undefined. It is removed at once, so that neither the history nor a
 * copied address holds it.
 */
export function takeCode(): string | undefined {
  const { hash, pathname, search } = window.location;
  if (!hash.startsWith(NAME)) {
    return undefined;
  }
  window.history.replaceState(null, '', pathname + search);
  return hash.slice(NAME.length);
}
