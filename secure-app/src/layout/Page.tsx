import { useLayoutEffect, useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';

interface PageProps {
  title: string;
  /** What everybody must know at once. Its place is always there, so screen readers notice it. */
  status?: string | undefined;
  /** Not when something else on the page is the place for that. */
  hasStatus?: boolean;
  /** Whether a notice on it is the news, and takes the focus instead of the title. */
  startsAtNotice?: boolean;
  children?: ReactNode;
}

/** One card under the product name. The title of the window never changes, because the browser keeps it. */
export function Page(props: PageProps) {
  const { title, status, hasStatus = true, startsAtNotice = false, children } = props;
  const { t } = useTranslation();
  const heading = useRef<HTMLHeadingElement>(null);
  // Another screen: the keyboard and a screen reader go on at its beginning.
  useLayoutEffect(() => {
    if (!startsAtNotice) {
      heading.current?.focus();
    }
  }, [title, startsAtNotice]);
  return (
    // Large text leaves the space around it as it is, so there is room for the words on a narrow
    // phone. What is still too long, such as a name, is broken and widens nothing.
    <main className="grid min-h-dvh content-center justify-items-center gap-4 bg-sea p-[16px] wrap-anywhere text-ink">
      <p className="text-lg font-bold">{t('product')}</p>
      <section className="grid w-full max-w-2xl gap-5 rounded-3xl border border-line bg-paper p-[24px] sm:p-[32px]">
        <h1 ref={heading} tabIndex={-1} className="text-2xl font-bold outline-none">
          {title}
        </h1>
        {hasStatus && (
          <p
            role="status"
            className={
              status ? 'rounded-xl bg-needbg px-4 py-3 font-semibold text-need' : 'sr-only'
            }
          >
            {status}
          </p>
        )}
        {children}
      </section>
    </main>
  );
}
