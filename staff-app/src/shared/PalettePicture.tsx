import { LAVENDER, type Palette } from '@filesacross/ui-tokens/palettes';
import { LAVENDER_COLOURS } from '@filesacross/ui-tokens/practiceColour';

/** A small screen in the colours of a palette, in the mode of the page. Its name stands beside it. */
export function PalettePicture({ palette }: { palette: Palette }) {
  return (
    <svg
      viewBox="0 0 48 30"
      aria-hidden="true"
      data-palette={palette}
      style={palette === LAVENDER ? LAVENDER_COLOURS : undefined}
      className="h-10 w-16 shrink-0"
    >
      <rect x="0.5" y="0.5" width="47" height="29" rx="5" className="fill-sea stroke-soft" />
      <rect x="10" y="5" width="28" height="20" rx="3" className="fill-paper stroke-line" />
      <path d="M14 10H30M14 14H26" className="stroke-ink" strokeWidth="1.5" strokeLinecap="round" />
      <rect x="14" y="17.5" width="20" height="4.5" rx="2" className="fill-act" />
    </svg>
  );
}
