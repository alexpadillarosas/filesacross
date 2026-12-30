/**
 * A name inside a sentence, also in one for a screen reader. When it is written from right to left, it
 * leaves everything around it in its place.
 */
export const isolated = (name: string) => `\u2068${name}\u2069`;
