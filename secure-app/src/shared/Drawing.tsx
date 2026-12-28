import { pathOf, type Strokes } from './strokes';

/** What somebody drew, in the field that the server knows. */
export const Drawing = ({ strokes }: { strokes: Strokes }) => (
  <path
    d={pathOf(strokes)}
    fill="none"
    stroke="currentColor"
    strokeWidth={6}
    strokeLinecap="round"
    strokeLinejoin="round"
  />
);
