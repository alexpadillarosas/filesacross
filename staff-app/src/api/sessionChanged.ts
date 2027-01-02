/**
 * The session has ended, or another tab has gone on to another step. Or the Super Admin doesn't act in
 * this practice any more. Then the page asks what is the matter, and keeps what was typed.
 */
export const sessionChanged = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-signed-in' || error?.code === 'not-allowed' || error?.code === 'help-ended';
