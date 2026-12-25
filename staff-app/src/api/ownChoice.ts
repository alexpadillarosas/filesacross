/** What an account holds of something that everybody chooses for their own screens. */
export interface Stored<T> {
  value: T;
  /** Goes up with each choice, so the server notices a press that arrives late. */
  version: number;
}

/** "changed" when there was another choice since, or when somebody else is signed in by now. */
export type SaveResult<S> = S | 'changed' | 'session-changed';
