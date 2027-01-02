import { useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { EmailText } from '../../api/emailWords';

const isBold = (line: string): boolean =>
  line.length > 4 && line.startsWith('**') && line.endsWith('**');

interface PreviewProps extends EmailText {
  /** Whether it shows the mark of an urgent Request, which most emails don't have. */
  hasMark: boolean;
}

/** An email as its reader sees it. Its link is only text, because it opens nothing. */
export function Preview({ subject, body, hasMark }: PreviewProps) {
  const { t } = useTranslation();
  const place = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    place.current?.focus();
  }, []);
  return (
    <section
      ref={place}
      tabIndex={-1}
      aria-label={t('emailWords.preview')}
      className="grid gap-2 rounded-xl border border-line px-4 py-3 wrap-anywhere"
    >
      <h3 className="font-semibold">{t('emailWords.preview')}</h3>
      <p className="text-sm text-soft">
        {[t('emailWords.previewHelp'), ...(hasMark ? [t('emailWords.previewMark')] : [])].join(' ')}
      </p>
      <p className="font-semibold">{subject}</p>
      <div>
        {body.split('\n').map((line, at) => (
          <p key={at} className="min-h-[1lh]">
            {isBold(line) ? <strong>{line.slice(2, -2)}</strong> : line}
          </p>
        ))}
      </div>
    </section>
  );
}
