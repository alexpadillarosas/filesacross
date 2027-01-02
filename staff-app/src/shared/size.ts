const KB = 1024;
const MB = KB * KB;

const number = (value: number, digits: number, language: string) =>
  new Intl.NumberFormat(language, { maximumFractionDigits: digits }).format(value);

/** As Windows counts, so that nobody sees two sizes of one file. Never "0 KB" for what isn't empty. */
export function sizeOf(bytes: number, language: string): string {
  const kb = Math.max(1, Math.round(bytes / KB));
  return kb < KB
    ? `${number(kb, 0, language)} KB`
    : `${number(bytes / MB, bytes < 10 * MB ? 1 : 0, language)} MB`;
}
