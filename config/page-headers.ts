/** The headers of every page (AD-2, Q-48). Passkeys can be made and used on none. */
const PAGE_HEADERS = {
  'Content-Security-Policy': [
    "default-src 'none'",
    "script-src 'self'",
    "style-src 'self'",
    "img-src 'self'",
    "font-src 'self'",
    "connect-src 'self'",
    "base-uri 'none'",
    "form-action 'none'",
    "frame-ancestors 'none'",
  ].join('; '),
  'Cross-Origin-Opener-Policy': 'same-origin',
  'Permissions-Policy': 'publickey-credentials-create=(), publickey-credentials-get=()',
  'Referrer-Policy': 'no-referrer',
  'Strict-Transport-Security': 'max-age=31536000',
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
};

/** The headers of the app for visitors. The production web proxy must send the same, as for staff. */
export const VISITOR_HEADERS = PAGE_HEADERS;

/** The only app where passkeys work. */
export const STAFF_HEADERS = {
  ...PAGE_HEADERS,
  'Permissions-Policy': 'publickey-credentials-create=(self), publickey-credentials-get=(self)',
};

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
