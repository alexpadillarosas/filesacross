const KB = 1024;
const MB = KB * KB;

const number = (value: number, digits: number) =>
  new Intl.NumberFormat('en-AU', { maximumFractionDigits: digits }).format(value);

/** As Windows counts, so that nobody sees two sizes of one file. Never "0 KB" for what isn't empty. */
export const sizeOf = (bytes: number) =>
  bytes < MB
    ? `${number(Math.max(1, Math.round(bytes / KB)), 0)} KB`
    : `${number(bytes / MB, bytes < 10 * MB ? 1 : 0)} MB`;
