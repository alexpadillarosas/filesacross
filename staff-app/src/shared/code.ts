/** The digits of a code from an authenticator app, which many apps show as "123 456". */
export const digitsOf = (typed: string): string => typed.replace(/\s/g, '');
export const isCode = (typed: string): boolean => /^\d{6}$/.test(digitsOf(typed));
