import { useLayoutEffect, useRef } from 'react';

interface NoticeProps {
  id?: string;
  text: string | undefined;
  /** Another number means that it happened again. */
  time?: number;
  /** For what must be read before anything else. */
  takesFocus?: boolean;
}

/** Something that must be noticed. Read aloud when it appears. */
export function Notice({ id, text, time, takesFocus = false }: NoticeProps) {
  const place = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (takesFocus && text) {
      place.current?.focus();
    }
  }, [takesFocus, text, time]);
  return (
    <p
      id={id}
      ref={place}
      role="alert"
      tabIndex={takesFocus ? -1 : undefined}
      className={text ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
    >
      {text}
    </p>
  );
}
