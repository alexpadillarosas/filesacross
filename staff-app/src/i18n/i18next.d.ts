import 'i18next';
import type words from './en-AU.json';

declare module 'i18next' {
  /** A word that isn't in the language file doesn't compile. */
  interface CustomTypeOptions {
    resources: { translation: typeof words };
  }
}
