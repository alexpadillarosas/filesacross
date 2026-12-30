import type { ListedRequest } from '../../api/requests';
import { forgetQuestions } from './oneAtATime';

export type RequestStatus = NonNullable<ListedRequest['status']>;

/** What somebody looks for among the Requests of the practice. */
export interface Search {
  text: string;
  /** Without any, all count. */
  statuses: readonly RequestStatus[];
}

export const NO_SEARCH: Search = { text: '', statuses: [] };

export const isActive = ({ text, statuses }: Search) => text.trim() !== '' || statuses.length > 0;

/**
 * The words are the name of a Patient. So they are only in the memory of this page, for the same
 * person in the same practice, and gone after signing out or loading the page again.
 */
let kept: { whose: string; search: Search } | undefined;

const whoseIs = (practice: string, person: string) => `${practice} ${person}`;

export function keepSearch(practice: string, person: string, search: Search): void {
  kept = { whose: whoseIs(practice, person), search };
}

export const keptSearch = (practice: string, person: string): Search =>
  kept?.whose === whoseIs(practice, person) ? kept.search : NO_SEARCH;

/** Whoever is signed in now. What anybody else looked for is forgotten. */
export function keepSearchOnlyOf(practice: string | undefined, person: string): void {
  if (kept?.whose !== whoseIs(practice ?? '', person)) {
    kept = undefined;
  }
}

export function forgetSearch(): void {
  kept = undefined;
  forgetQuestions();
}
