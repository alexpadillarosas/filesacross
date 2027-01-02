/** Details with their names. */
export const Lines = ({ lines }: { lines: readonly { label: string; value: string }[] }) => (
  <dl className="grid gap-3">
    {lines.map(({ label, value }) => (
      <div key={label} className="grid sm:grid-cols-[12rem_1fr]">
        <dt className="font-semibold">{label}</dt>
        <dd>
          {/* A name that is written from right to left leaves everything around it in its place. */}
          <bdi>{value}</bdi>
        </dd>
      </div>
    ))}
  </dl>
);
