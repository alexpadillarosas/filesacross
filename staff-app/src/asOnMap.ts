import type { OpenRequest } from './api/openRequests';
import type { OpenedRequest } from './api/requests';
import { isEnded } from './OpenedRequest';

/**
 * Whether it is as the Map shows it. Whatever else changes, the Map doesn't know.
 *
 * @param row on the Map, or nothing when it isn't there
 * @param before the row when this was asked last
 */
export function isAsOnMap(
  shown: OpenedRequest,
  row: OpenRequest | undefined,
  before: OpenRequest | undefined,
): boolean {
  if (!row) {
    return isEnded(shown);
  }
  const { status, sending, sent, resume, patient, oldPractice } = shown;
  // The release before says nothing of it, and it can still answer while this one is installed.
  const waiting = shown.waiting as OpenedRequest['waiting'] | undefined;
  const link = resume?.link;
  // The Request itself says only sometimes whether its link is on hold.
  const isOnHold =
    link === undefined || link === 'LOCKED' ? (before?.onHold ?? false) : link === 'ON_HOLD';
  const { id, name, suburb, state } = row.oldPractice;
  // What is added to files that arrived changes no status. The release before says nothing of it.
  const newest = Math.max(0, ...[...shown.rounds, ...shown.ended].map(({ round }) => round));
  const isSameRecord =
    !row.newestRound ||
    (row.newestRound === newest && (row.addedAt ?? '') === (shown.adding?.sentAt ?? ''));
  return (
    row.status === status &&
    isSameRecord &&
    row.aboutToLeave === Boolean(sending?.pending) &&
    row.locked === Boolean(sent?.lockedAt) &&
    row.onHold === isOnHold &&
    row.needsAction === (waiting?.needsAction ?? false) &&
    row.patient === patient &&
    id === oldPractice.id &&
    name === oldPractice.name &&
    suburb === oldPractice.suburb &&
    state === oldPractice.state
  );
}
