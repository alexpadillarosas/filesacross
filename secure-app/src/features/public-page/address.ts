/** The fixed part before the address of every public page. People type it from a poster. */
const START = /^\/p(\/|$)/i;

/**
 * What stands after "/p/", as it was typed, without one "/" at its end. Nothing for another part of
 * the app.
 */
export function pageAddressIn({ pathname }: Pick<Location, 'pathname'>): string | undefined {
  return START.test(pathname) ? pathname.replace(START, '').replace(/\/$/, '') : undefined;
}
