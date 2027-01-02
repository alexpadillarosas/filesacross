import 'i18next';
import type words from './en-AU.json';
import type wordsOfPublicForm from './public-form.en-AU.json';

declare module 'i18next' {
  /** A word that isn't in the language files doesn't compile. */
  interface CustomTypeOptions {
    /** The second one is there only on the public page of a practice: see publicForm.ts. */
    resources: { translation: typeof words & typeof wordsOfPublicForm };
  }
}
