import type { OldPractice } from '../api/directory';

/** What another page gives to the one of the Old Practices, so that it opens this one. */
export interface DirectoryStart {
  entry: OldPractice;
  /** For whom. Somebody else can sign in before it is opened. */
  practice: string;
  email: string;
}
