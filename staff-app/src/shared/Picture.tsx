import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Problem } from './Problem';
import { ToggleButton } from './ToggleButton';
import { TextButton } from './TextButton';

interface PictureProps {
  content: Blob;
  /** What a screen reader says in its place. */
  label: string;
  /** Somebody can see it now. */
  onDrawn?: (() => void) | undefined;
}

/** So many dots at most, because some browsers draw nothing on a larger one. */
const MOST_DOTS = 16_000_000;

/**
 * A picture that came through the checks. It is drawn, so the page needs no address for it, and
 * nothing in it can be anything but a picture.
 */
export function Picture({ content, label, onDrawn }: PictureProps) {
  const { t } = useTranslation();
  const canvas = useRef<HTMLCanvasElement>(null);
  const [picture, setPicture] = useState<ImageBitmap>();
  const [hasFailed, setFailed] = useState(false);
  /** How often it was turned to the right. */
  const [turns, setTurns] = useState(0);
  const [isLarge, setLarge] = useState(false);
  useEffect(() => {
    let isOver = false;
    let own: ImageBitmap | undefined;
    createImageBitmap(content).then(
      (found) => {
        own = found;
        if (isOver) {
          found.close();
        } else {
          setPicture(found);
        }
      },
      () => {
        if (!isOver) {
          setFailed(true);
        }
      },
    );
    return () => {
      isOver = true;
      own?.close();
    };
  }, [content]);
  const drawn = useRef(onDrawn);
  useEffect(() => {
    drawn.current = onDrawn;
  }, [onDrawn]);
  useEffect(() => {
    const place = canvas.current;
    const pen = place?.getContext('2d');
    if (!place || !pen || !picture) {
      return;
    }
    const scale = Math.min(1, Math.sqrt(MOST_DOTS / (picture.width * picture.height)));
    const width = Math.max(1, Math.floor(picture.width * scale));
    const height = Math.max(1, Math.floor(picture.height * scale));
    const isSideways = turns % 2 === 1;
    place.width = isSideways ? height : width;
    place.height = isSideways ? width : height;
    pen.translate(place.width / 2, place.height / 2);
    pen.rotate((turns * Math.PI) / 2);
    pen.drawImage(picture, -width / 2, -height / 2, width, height);
    drawn.current?.();
  }, [picture, turns]);
  return (
    <div className="grid w-full gap-3">
      <Problem text={hasFailed ? t('picture.failed') : undefined} />
      {!hasFailed && (
        <>
          <div className="flex flex-wrap gap-x-6 gap-y-2">
            <ToggleButton label={t('picture.larger')} isPressed={isLarge} onPress={setLarge} />
            <TextButton
              label={t('picture.turn')}
              onClick={() => {
                setTurns((before) => (before + 1) % 4);
              }}
            />
          </div>
          {/* The keyboard can move it, too. */}
          <div
            role="group"
            aria-label={t('picture.place')}
            tabIndex={0}
            className="max-h-[80vh] overflow-auto rounded-xl border border-line"
          >
            <canvas
              ref={canvas}
              role="img"
              aria-label={label}
              className={`block h-auto max-w-none ${isLarge ? 'w-[250%]' : 'w-full'}`}
            />
          </div>
        </>
      )}
    </div>
  );
}
