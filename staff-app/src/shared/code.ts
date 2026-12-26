/** The digits of a code from an authenticator app, which many apps show as "123 456". */
export const digitsOf = (typed: string): string => typed.replace(/\s/g, '');
export const isCode = (typed: string): boolean => /^\d{6}$/.test(digitsOf(typed));
/**
 * 24 letters and digits, with spaces and dashes of any kind, which programs put in when they copy.
 * The server decides whether it is right.
 */
export const isRecoveryCode = (typed: string): boolean =>
  /^[a-z\d]{24}$/i.test(typed.replace(/[\s\p{Z}\p{Cf}\p{Pd}\u2212]/gu, ''));
