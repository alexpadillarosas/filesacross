import { useMemo } from 'react';
import { encode } from 'uqr';

interface QrCodeProps {
  text: string;
  label: string;
  /** The classes for how wide it is, when that matters. */
  size?: string;
}

/** Drawn here, so that the key in it goes to nobody else. */
export function QrCode({ text, label, size: width = 'w-56' }: QrCodeProps) {
  const { size, path } = useMemo(() => {
    const { data, size } = encode(text, { ecc: 'M', border: 4 });
    const squares = data.flatMap((row, y) =>
      row.flatMap((dark, x) => (dark ? [`M${String(x)} ${String(y)}h1v1h-1z`] : [])),
    );
    return { size, path: squares.join('') };
  }, [text]);
  return (
    <svg
      role="img"
      aria-label={label}
      viewBox={`0 0 ${String(size)} ${String(size)}`}
      shapeRendering="crispEdges"
      className={`${width} justify-self-center rounded-xl bg-codebg fill-code`}
    >
      <path d={path} />
    </svg>
  );
}
