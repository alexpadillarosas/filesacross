import { i18n } from './index';
import words from './public-form.en-AU.json';

/** Only the public page of a practice loads this, so that nobody else waits for its words. */
i18n.addResourceBundle('en-AU', 'translation', words, true);
