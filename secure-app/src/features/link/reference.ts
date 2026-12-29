const LONGEST_TYPED = 100;
/** Every kind of space, and characters that nobody can see. Copied text often has them. */
const UNSEEN = /[\s\p{Z}\p{C}]/gu;
const DASHES = /[\p{Pd}\u2212]/gu;
/** None that look alike, such as 0 and O, and no vowels. */
const WHOLE = /^[2-9CDFGHJKMNPQRTVWXY]{6}$/;

/**
 * What somebody typed or pasted, as the emails write it, or undefined when it can't be a Reference.
 * The server judges in the same way, in References.java.
 */
export function readReference(typed: string): string | undefined {
  if (typed.length > LONGEST_TYPED) {
    return undefined;
  }
  const signs = typed
    .replace(UNSEEN, '')
    .normalize('NFKC')
    .replace(UNSEEN, '')
    .replace(DASHES, '')
    .toUpperCase();
  return WHOLE.test(signs) ? `${signs.slice(0, 3)}-${signs.slice(3)}` : undefined;
}
