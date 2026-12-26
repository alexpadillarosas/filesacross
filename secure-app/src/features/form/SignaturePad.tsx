import { useRef, type PointerEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { TextButton } from '../../shared/Buttons';
import {
  canDraw,
  HEIGHT,
  inField,
  pathOf,
  penDown,
  penMoved,
  WIDTH,
  type Strokes,
} from './drawing';

interface SignaturePadProps {
  /** Of the explanation. */
  id: string;
  strokes: Strokes;
  busy: boolean;
  onDraw: (change: (strokes: Strokes) => Strokes) => void;
}

/** For a finger, a pen or a mouse. Whoever has none of them types the name instead. */
export function SignaturePad({ id, strokes, busy, onDraw }: SignaturePadProps) {
  const { t } = useTranslation();
  /** One pen at a time, so a hand that rests on the glass draws nothing. */
  const pen = useRef<number>(undefined);
  const point = (event: PointerEvent) =>
    inField(event, event.currentTarget.getBoundingClientRect());
  const lift = (event: PointerEvent) => {
    if (pen.current === event.pointerId) {
      pen.current = undefined;
    }
  };
  return (
    <div className="grid gap-2">
      <p id={id}>{t('sign.pad')}</p>
      <div className="overflow-hidden rounded-xl border border-soft">
        <svg
          viewBox={`0 0 ${String(WIDTH)} ${String(HEIGHT)}`}
          role="img"
          aria-describedby={id}
          aria-label={t(strokes.length > 0 ? 'sign.drawn' : 'sign.empty')}
          // The page doesn't move under the finger.
          className="block w-full cursor-crosshair touch-none select-none"
          onPointerDown={(event) => {
            if (busy || pen.current !== undefined || event.button !== 0 || !canDraw(strokes)) {
              return;
            }
            pen.current = event.pointerId;
            // A line goes on when the finger leaves the box for a moment.
            event.currentTarget.setPointerCapture(event.pointerId);
            const at = point(event);
            onDraw((before) => penDown(before, at));
          }}
          onPointerMove={(event) => {
            if (busy || pen.current !== event.pointerId) {
              return;
            }
            const at = point(event);
            onDraw((before) => penMoved(before, at));
          }}
          onPointerUp={lift}
          onPointerCancel={lift}
          onLostPointerCapture={lift}
        >
          <path
            d={pathOf(strokes)}
            fill="none"
            stroke="currentColor"
            strokeWidth={6}
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
      </div>
      <TextButton
        label={t('sign.clear')}
        busy={busy}
        onClick={() => {
          onDraw(() => []);
        }}
      />
    </div>
  );
}
