/** The session has ended, or another tab has gone on to another step. */
export const sessionChanged = (error: { code: string } | undefined): boolean =>
  error?.code === 'not-signed-in' || error?.code === 'not-allowed';
