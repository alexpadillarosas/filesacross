import i18next from 'i18next';
import { initReactI18next } from 'react-i18next';
import words from './en-AU.json';

/** Every word on a screen comes from the language file. */
export const i18n = i18next.createInstance();

void i18n.use(initReactI18next).init({
  lng: 'en-AU',
  resources: { 'en-AU': { translation: words } },
  initAsync: false,
  interpolation: { escapeValue: false }, // React does this
});
