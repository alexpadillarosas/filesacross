import { useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { forgetFocus, hasLostFocus } from '../shared/focus';
import { TextButton } from '../shared/TextButton';

interface PanelProps {
  title: string;
  /** Beside something else, or alone where there is no room for both. */
  isBeside: boolean;
  /** The ID of what it belongs to. Escape closes it from there too. */
  beside: string;
  /** Links to more about it, after "Close". */
  ways?: ReactNode;
  /** With what has the keyboard beside it, when that is where somebody pressed Escape. */
  onClose: (from?: Element) => void;
  children: ReactNode;
}

/** What somebody typed or chose that is gone once the field is. The fields say it themselves. */
const UNSAVED = '[data-unsaved]';

/** Whoever types or chooses there leaves the field first. */
const isBeingFilledIn = (target: Element) =>
  target instanceof HTMLSelectElement ||
  ((target instanceof HTMLTextAreaElement ||
    (target instanceof HTMLInputElement && !['checkbox', 'radio'].includes(target.type))) &&
    target.value !== '');

/** The key ends the input of a composed character. Some browsers say that only by the number. */
const isComposing = (event: KeyboardEvent & { readonly keyCode: number }) =>
  // eslint-disable-next-line @typescript-eslint/no-deprecated -- Nothing else says it in Safari.
  event.isComposing || event.keyCode === 229;

/**
 * A second part of a page, with its own heading. It isn't a dialog, because what is beside it stays
 * usable. It is as high as the window at most, and then moves by itself. Escape closes it as "Close"
 * does, for whoever is in it or at what it belongs to.
 */
export function Panel(props: PanelProps) {
  const { title, isBeside, beside, ways, onClose, children } = props;
  const { t } = useTranslation();
  const id = useId();
  const here = useRef<HTMLElement>(null);
  /** The next Escape closes it, whatever is typed in it. */
  const [isWarned, setWarned] = useState(false);
  // Before the heading gets the focus below, because somebody can press Escape at once.
  useLayoutEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const { target } = event;
      const panel = here.current;
      if (
        event.key !== 'Escape' ||
        // Somebody holds it.
        event.repeat ||
        event.defaultPrevented ||
        isComposing(event) ||
        !(target instanceof Element) ||
        !panel
      ) {
        return;
      }
      const isIn = panel.contains(target);
      const isAtMap = target.closest(`#${beside}`) !== null;
      if (!isIn && !isAtMap && target !== document.body) {
        return;
      }
      const isLosing = !isWarned && panel.querySelector(UNSAVED) !== null;
      if (isLosing) {
        setWarned(true);
        panel.scrollTop = 0;
      }
      if (isAtMap) {
        // They stay where they are.
        if (!isLosing) {
          onClose(target);
        }
      } else if (isLosing || (isIn && !isWarned && isBeingFilledIn(target))) {
        panel.querySelector('h2')?.focus();
      } else {
        onClose();
      }
    };
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('keydown', onKey);
    };
  }, [beside, isWarned, onClose]);
  useLayoutEffect(() => {
    // After every change, and after what is in it did about it by itself.
    if (here.current && hasLostFocus(here.current)) {
      here.current.querySelector('h2')?.focus({ preventScroll: true });
    }
  });
  useLayoutEffect(() => {
    const panel = here.current;
    return () => {
      if (panel) {
        forgetFocus(panel);
      }
    };
  }, []);
  const goOn = () => {
    setWarned(false);
  };
  return (
    <section
      ref={here}
      data-panel
      aria-labelledby={id}
      // Whoever goes on in it is asked again.
      onChange={goOn}
      onClick={goOn}
      className={`@container/panel grid min-w-0 content-start gap-5 rounded-2xl border-2 border-land2 bg-paper p-4 contrast-more:border-ink ${isBeside ? 'sticky top-4 max-h-[calc(100dvh-2rem)] self-start overflow-y-auto' : 'relative'}`}
    >
      <h2 id={id} tabIndex={-1} className="text-xl font-bold wrap-anywhere">
        {title}
      </h2>
      <p
        aria-live="polite"
        className={isWarned ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
      >
        {isWarned && t('map.panel.unsaved')}
      </p>
      <div className="flex flex-wrap items-center gap-x-5 gap-y-1">
        <TextButton
          label={t('map.panel.close')}
          onClick={() => {
            onClose();
          }}
        />
        {ways}
      </div>
      {children}
    </section>
  );
}
