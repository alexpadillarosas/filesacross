/** Why something wasn't accepted. Read aloud when it appears. */
export function Problem({ text }: { text: string | undefined }) {
  return (
    <p role="alert" className={text && 'rounded-xl bg-needbg px-4 py-3 text-need'}>
      {text}
    </p>
  );
}
