import createClient from 'openapi-fetch';
import type { paths } from './generated/staff';

/** The app calls only its own API, at its own address. */
export const api = createClient<paths>({
  baseUrl: import.meta.env.VITE_ORIGIN,
  cache: 'no-store',
  redirect: 'error',
});
