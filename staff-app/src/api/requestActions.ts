import type { paths } from './generated/staff';

type Practice = '/api/staff/practices/{practice}';

/**
 * What belongs to a practice and to none of its Requests. Anything else counts as something about
 * Requests, also under a name that is new, so that nobody forgets the Map.
 */
type Other =
  | 'arrivals'
  | 'checks'
  | 'details'
  | 'directory'
  | 'help'
  | 'invitations'
  | 'people'
  | 'public-page'
  | 'reply-inbox'
  | 'settings'
  | 'stop-new-requests'
  | 'stops'
  | 'suspend'
  | 'team';

type AboutRequests<Path> = Path extends
  Practice | `${Practice}/${Other}` | `${Practice}/${Other}/${string}`
  ? never
  : Path extends `${Practice}/${infer Rest}`
    ? Rest
    : never;

/**
 * About one Request or its form, but at an address that isn't below. There is none, which a test makes
 * sure of.
 */
export type RequestPathElsewhere = {
  [Path in keyof paths]: Path extends `${string}{${'request' | 'pack'}}${string}`
    ? AboutRequests<Path> extends never
      ? Path
      : never
    : never;
}[keyof paths];

type Methods<Path> = {
  [Method in keyof Path]: Method extends 'get' | 'post' | 'put' | 'patch' | 'delete'
    ? [Exclude<Path[Method], undefined>] extends [never]
      ? never
      : Uppercase<Method>
    : never;
}[keyof Path];

/**
 * Every question about the Requests of a practice that the server knows, such as
 * "POST requests/{request}/send". A test has a row for each of them, which says how the Map offers it.
 */
export type RequestEndpoint = {
  [Path in keyof paths]: AboutRequests<Path> extends never
    ? never
    : `${Exclude<Methods<paths[Path]>, undefined>} ${AboutRequests<Path>}`;
}[keyof paths];
