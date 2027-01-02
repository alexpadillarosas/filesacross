import { useLayoutEffect, useRef } from 'react';

interface ProblemProps {
  text: string | undefined;
  /** For a message that must be read before the next press. */
  takesFocus?: boolean;
}

/** Why something wasn't accepted. Read aloud when it appears. */
export function Problem({ text, takesFocus = false }: ProblemProps) {
  const place = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (takesFocus && text) {
      place.current?.focus();
    }
  }, [takesFocus, text]);
  return (
    <p
      ref={place}
      role="alert"
      tabIndex={takesFocus ? -1 : undefined}
      className={text && 'rounded-xl bg-needbg px-4 py-3 text-need'}
    >
      {text}
    </p>
  );
}
