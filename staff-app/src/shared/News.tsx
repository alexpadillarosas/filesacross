import { useLayoutEffect, useRef } from 'react';

interface NewsProps {
  text: string | undefined;
  /** When what had the focus has gone. */
  takesFocus?: boolean;
}

/** What went well. Read aloud when it appears. */
export function News({ text, takesFocus = false }: NewsProps) {
  const place = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (takesFocus && text) {
      place.current?.focus();
    }
  }, [takesFocus, text]);
  return (
    <p
      ref={place}
      aria-live="polite"
      tabIndex={takesFocus ? -1 : undefined}
      className={text && 'rounded-xl bg-okbg px-4 py-3 text-ok'}
    >
      {text}
    </p>
  );
}
