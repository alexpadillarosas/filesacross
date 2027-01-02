/**
 * @param connections where the page may send something to
 * @param more further rules
 */
const policy = (connections: string, ...more: string[]) =>
  [
    "default-src 'none'",
    "script-src 'self'",
    "style-src 'self'",
    "img-src 'self'",
    "font-src 'self'",
    `connect-src ${connections}`,
    ...more,
    "base-uri 'none'",
    "form-action 'none'",
    "frame-ancestors 'none'",
  ].join('; ');

const connectionsTo = (uploads?: string) =>
  uploads ? `'self' ${new URL(uploads).origin}` : "'self'";

/** The headers of every page (AD-2, Q-48). Passkeys can be made and used on none. */
const PAGE_HEADERS = {
  'Content-Security-Policy': policy("'self'"),
  'Cross-Origin-Opener-Policy': 'same-origin',
  'Permissions-Policy': 'publickey-credentials-create=(), publickey-credentials-get=()',
  'Referrer-Policy': 'no-referrer',
  'Strict-Transport-Security': 'max-age=31536000',
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
};

/**
 * The headers of the app for visitors. The production web proxy must send the same, as for staff.
 *
 * @param uploads the address of the store that takes the files of practices. Without one, the page can
 *   send something only to our own server
 */
export const visitorHeaders = (uploads?: string) =>
  uploads
    ? { ...PAGE_HEADERS, 'Content-Security-Policy': policy(connectionsTo(uploads)) }
    : PAGE_HEADERS;

/**
 * The headers of the app for Staff, the only one where passkeys work.
 *
 * @param records the address of the store that gives out received files. Each download begins in a
 *   frame of its own, so this is the only address that a frame can have. Without one, there is none
 * @param uploads the address of the store that takes scans of paper forms, as for visitors
 */
export const staffHeaders = (records?: string, uploads?: string) => ({
  ...PAGE_HEADERS,
  'Content-Security-Policy': policy(
    connectionsTo(uploads),
    records ? `frame-src ${new URL(records).origin}` : 'frame-src',
  ),
  'Permissions-Policy': 'publickey-credentials-create=(self), publickey-credentials-get=(self)',
});

/**
 * The headers of the public website. Stricter: it asks no server for anything and shows no picture
 * file. infra/website.yaml must send the same.
 */
export const WEBSITE_HEADERS = {
  ...PAGE_HEADERS,
  'Content-Security-Policy': [
    "default-src 'none'",
    "script-src 'self'",
    "style-src 'self'",
    "base-uri 'none'",
    "form-action 'none'",
    "frame-ancestors 'none'",
  ].join('; '),
};
