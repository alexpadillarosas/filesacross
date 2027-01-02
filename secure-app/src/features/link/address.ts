/** The path of the link in the email. What comes after "#" never reaches a server or its logs. */
const PATH = '/upload';
/** What stays in the address, so that the page can be loaded again. It is no secret. */
const OPEN = '#open=';
/** From the box on the website. */
const REFERENCE = '#reference=';
/** The page for typing it, with an empty box. */
export const TYPE_REFERENCE = `/${REFERENCE}`;
/** Those of a form that is signed: from a code on a screen, and from an email. */
const FORMS = ['#form=', '#sign='];

/** Which part of the app an address belongs to. */
export type Part = 'link' | 'reference' | 'form';

export function partOf({ pathname, hash }: Location): Part {
  if (hash.startsWith(REFERENCE)) {
    return 'reference';
  }
  return pathname === PATH && !FORMS.some((form) => hash.startsWith(form)) ? 'link' : 'form';
}

/** What an address of a link holds: its token, or only which one it is. */
export type Taken = { token: string } | { link: string } | undefined;

/** The token is removed at once, so that neither the history nor a copied address holds it. */
export function takeLink(): Taken {
  const { hash } = window.location;
  if (hash.startsWith(OPEN)) {
    return { link: hash.slice(OPEN.length) };
  }
  forgetLink();
  return hash.length > 1 ? { token: hash.slice(1) } : undefined;
}

/** So that this page is still about the same Request when it is loaded again. */
export function keepLink(link: string) {
  window.history.replaceState(null, '', PATH + OPEN + link);
}

/** Nothing is open any more, so loading the page again opens nothing either. */
export function forgetLink() {
  window.history.replaceState(null, '', PATH);
}

/** More than anybody types, also with spaces. */
const LONGEST = 100;

/**
 * The Reference that somebody typed on the website, or nothing. It is removed at once, so that
 * neither the history nor a copied address holds it. It can be anything, because everybody can make
 * such an address, so it only fills in the box.
 */
export function takeReference(): string {
  const { hash } = window.location;
  if (!hash.startsWith(REFERENCE)) {
    return '';
  }
  window.history.replaceState(null, '', '/');
  try {
    return decodeURIComponent(hash.slice(REFERENCE.length)).slice(0, LONGEST);
  } catch {
    // A "%" that means nothing.
    return '';
  }
}
