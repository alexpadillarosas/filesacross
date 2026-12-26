/** As an ABN is usually written: 12 345 678 901. */
export const groupAbn = (digits: string): string =>
  digits.replace(/^(\d{2})(\d{3})(\d{3})(\d{3})$/, '$1 $2 $3 $4');
