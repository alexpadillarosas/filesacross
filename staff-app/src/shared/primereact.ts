import type { APIOptions } from 'primereact/api';

/**
 * PrimeReact gives the behaviour, and our own classes the look. Even then it adds some styles to the
 * page, which our strict headers refuse. So they go to a place that is never shown.
 */
export const PRIMEREACT: Partial<APIOptions> = {
  unstyled: true,
  styleContainer: document.createElement('div'),
};
