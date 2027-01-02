import createClient from 'openapi-fetch';
import type { paths } from './generated/staff';
import { helpEntry } from './helpEntry';
import { watchActions } from './unseenFailures';

/** The app calls only its own API, at its own address. */
export const api = createClient<paths>({
  baseUrl: import.meta.env.VITE_ORIGIN,
  cache: 'no-store',
  redirect: 'error',
});

// Each call says for itself whether the Super Admin acts in a practice. Without it, the server would
// take the call for one of the Super Admin, with other rights than this tab shows.
api.use({
  onRequest({ request }) {
    const entry = helpEntry();
    // One that names an entry already ends that one, whatever this tab does now.
    if (entry && !request.headers.has('FilesAcross-Help')) {
      request.headers.set('FilesAcross-Help', entry);
    }
    return request;
  },
});

api.use(watchActions);
