import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { TextButton } from './Buttons';
import { Notice } from './Notice';

interface PictureProps {
  content: Blob;
  /** What a screen reader says in its place. */
  label: string;
}

/** So many dots at most, because some browsers draw nothing on a larger one. */
const MOST_DOTS = 16_000_000;

/**
 * A picture that came through the checks. It is drawn, so the page needs no address for it, and
 * nothing in it can be anything but a picture.
 */
export function Picture({ content, label }: PictureProps) {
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
  }, [picture, turns]);
  return (
    <div className="grid w-full gap-3">
      <Notice text={hasFailed ? t('link.paper.failed') : undefined} />
      {!hasFailed && (
        <>
          <div className="flex flex-wrap gap-x-6 gap-y-2">
            <TextButton
              label={t('link.paper.larger')}
              isPressed={isLarge}
              onClick={() => {
                setLarge(!isLarge);
              }}
            />
            <TextButton
              label={t('link.paper.turn')}
              onClick={() => {
                setTurns((before) => (before + 1) % 4);
              }}
            />
          </div>
          {/* The keyboard can move it, too. */}
          <div
            role="group"
            aria-label={t('link.paper.place')}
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
