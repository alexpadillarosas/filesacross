/** What a page says at its top. */
export interface Status {
  status?: string | undefined;
  statusKind?: 'neutral' | 'problem';
}
