import type { SignerForm } from '../../api/forms';

/** Details with their names, as the form says them. */
export const Lines = ({ lines }: { lines: SignerForm['details'] }) => (
  <dl className="grid gap-3">
    {lines.map(({ label, value }) => (
      <div key={label} className="grid sm:grid-cols-[12rem_1fr]">
        <dt className="font-semibold">{label}</dt>
        <dd>{value}</dd>
      </div>
    ))}
  </dl>
);
