import { Button } from 'primereact/button';
import { useEffect, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { HELP_BAR } from './helping';

interface HelpBarProps {
  /** Of the practice. */
  name: string;
  /** Whether it is over, and only what was typed is still there. */
  isOver: boolean;
  /** Not with a poster for people outside. */
  isPrinted: boolean;
  /** What became of "Leave", when it was pressed. */
  leaving: 'asking' | 'failed' | undefined;
  onLeave: () => void;
  /** Once somebody has read that it is over. */
  onLeft: () => void;
}

/**
 * Which practice the Super Admin acts in, and the way out. It stays in sight on every screen, except
 * where the window is so low that nothing else would fit, or so narrow that its message would hide
 * the page. It stands beside the pages and not in them, so it stays when another one is drawn.
 */
export function HelpBar(props: HelpBarProps) {
  const { name, isOver, isPrinted, leaving, onLeave, onLeft } = props;
  const { t } = useTranslation();
  const busy = !isOver && leaving === 'asking';
  const failed = leaving === 'failed';
  const bar = useRef<HTMLElement>(null);
  const message = useRef<HTMLParagraphElement>(null);
  // Safari scrolls to a field without its scroll-margin, so the bar would hide what has the focus.
  useEffect(() => {
    let later = 0;
    const onFocus = ({ target }: FocusEvent) => {
      cancelAnimationFrame(later);
      later = requestAnimationFrame(() => {
        const end = bar.current?.getBoundingClientRect().bottom ?? 0;
        // Not after a click, which would miss a button that moves.
        if (
          target instanceof Element &&
          target.matches(':focus-visible') &&
          !bar.current?.contains(target)
        ) {
          const hidden = end - target.getBoundingClientRect().top;
          if (hidden > 0) {
            window.scrollBy(0, -hidden - 8);
          }
        }
      });
    };
    document.addEventListener('focusin', onFocus);
    return () => {
      cancelAnimationFrame(later);
      document.removeEventListener('focusin', onFocus);
    };
  }, []);
  useLayoutEffect(() => {
    // Also into sight, wherever somebody has scrolled to.
    if (isOver || failed) {
      message.current?.focus();
    }
  }, [isOver, failed]);

  return (
    <section
      ref={bar}
      id={HELP_BAR}
      aria-label={t('help.bar')}
      className={`sticky top-0 z-10 flex flex-wrap items-center justify-center gap-x-6 gap-y-1 border-b-4 border-need bg-needbg px-4 py-2 text-need ${isPrinted ? 'print:static' : 'print:hidden'} [@media(max-height:16rem)]:static ${isOver || failed ? 'max-sm:static' : ''}`}
    >
      <p className="flex min-w-0 items-center gap-2">
        {/* In the colour of ordinary text: the colour of a warning always comes with words. */}
        <svg
          aria-hidden="true"
          viewBox="0 0 24 24"
          className="size-6 shrink-0 fill-none stroke-current stroke-2 text-ink"
        >
          <path d="M4 21V8l8-5 8 5v13M9 21v-6h6v6M12 7v4M10 9h4" />
        </svg>
        <span className="min-w-0 wrap-anywhere">
          <strong>{name}</strong> <span>{t(isOver ? 'help.wasActing' : 'help.acting')}</span>
        </span>
      </p>
      <Button
        type="button"
        label={t(isOver ? 'help.goOn' : busy ? 'help.leaving' : 'help.leave')}
        className="cursor-pointer rounded-lg border-2 border-need px-3 py-1 font-semibold aria-disabled:cursor-progress print:hidden"
        aria-disabled={busy}
        onClick={isOver ? onLeft : busy ? undefined : onLeave}
      />
      <p ref={message} role="alert" tabIndex={-1} className="basis-full text-center empty:hidden">
        {isOver ? t('help.kept') : failed ? t('help.leaveFailed') : ''}
      </p>
    </section>
  );
}
