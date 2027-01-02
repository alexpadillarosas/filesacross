import { useContext, useLayoutEffect, useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { HELP_BAR, Helping } from './helping';

interface PageProps {
  title: string;
  /** For a screen with several steps under one title. */
  step?: string;
  /** What everybody must know at once. Its place is always there, so screen readers notice it. */
  status?: string | undefined;
  statusKind?: 'neutral' | 'problem';
  /** For lists with many facts. Everything else is easier to read in a narrow one. */
  isWide?: boolean;
  /** For the Map, which needs all the room there is. */
  isWidest?: boolean;
  /** Only what the page brings is printed, and not the title or the product. */
  isPoster?: boolean;
  children?: ReactNode;
}

/** One card in the middle of the page, under the product name. */
export function Page(props: PageProps) {
  const { title, step, status = '', statusKind = 'neutral', children } = props;
  const { isWide = false, isWidest = false, isPoster = false } = props;
  const { t } = useTranslation();
  const heading = useRef<HTMLHeadingElement>(null);
  const practice = useContext(Helping);

  // A new screen: the keyboard and a screen reader continue at its beginning.
  // In the same moment as it appears (here and in the shared parts), because a late change would take
  // the focus away from somebody who has already pressed Tab.
  useLayoutEffect(() => {
    // The bar is there before the page has loaded. Whoever is at its button or its message by then
    // stays there. Otherwise the key for "Leave" would go to the heading, and nothing would happen.
    if (!document.activeElement?.closest(`#${HELP_BAR}`)) {
      heading.current?.focus();
    }
  }, [title, step]);
  // The practice too, so that several tabs can be told apart.
  useLayoutEffect(() => {
    document.title = practice
      ? t('help.tab', { page: title, practice })
      : t('pageTitle', { page: title });
  }, [t, title, practice]);

  const colours = statusKind === 'problem' ? 'bg-needbg text-need' : 'bg-sea text-ink';
  return (
    <main
      className={`grid min-h-dvh content-center justify-items-center gap-4 bg-sea p-4 text-ink ${isPoster ? '[page:poster] print:block print:min-h-0 print:bg-codebg print:p-0' : ''} ${practice ? '[&_*]:scroll-mt-40' : ''}`}
    >
      <p className={`text-lg font-bold ${isPoster ? 'print:hidden' : ''}`}>{t('product')}</p>
      <section
        className={`grid w-full ${isWidest ? 'max-w-7xl sm:p-6' : `${isWide ? 'max-w-5xl' : 'max-w-md'} sm:p-8`} gap-5 rounded-3xl border border-line bg-paper p-6 ${isPoster ? 'print:block print:max-w-none print:rounded-none print:border-0 print:bg-codebg print:p-0' : ''}`}
      >
        <h1
          ref={heading}
          tabIndex={-1}
          className={`text-2xl font-bold outline-none ${isPoster ? 'print:hidden' : ''}`}
        >
          {title}
        </h1>
        <p
          role="status"
          className={status && `rounded-xl px-4 py-3 font-semibold ${colours} print:hidden`}
        >
          {status}
        </p>
        {children}
      </section>
    </main>
  );
}
