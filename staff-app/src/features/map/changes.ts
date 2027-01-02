import type { OpenRequest } from '../../api/openRequests';

/** What a screen reader hears when the Map shows something else. */
export type Change =
  { what: 'moved' | 'new' | 'gone'; request: OpenRequest } | { what: 'many'; count: number };

const isSame = (one: OpenRequest, other: OpenRequest) =>
  one.status === other.status &&
  one.aboutToLeave === other.aboutToLeave &&
  one.locked === other.locked &&
  one.onHold === other.onHold &&
  one.needsAction === other.needsAction;

/** One in words, and several as a number. A corrected name is nothing that happened. */
export function whatChanged(before: OpenRequest[], after: OpenRequest[]): Change | undefined {
  const old = new Map(before.map((request) => [request.id, request]));
  const now = new Set(after.map(({ id }) => id));
  const changes: Change[] = [
    ...after.flatMap((request): Change[] => {
      const was = old.get(request.id);
      if (!was) {
        return [{ what: 'new', request }];
      }
      return isSame(was, request) ? [] : [{ what: 'moved', request }];
    }),
    ...before
      .filter(({ id }) => !now.has(id))
      .map((request): Change => ({ what: 'gone', request })),
  ];
  return changes.length > 1 ? { what: 'many', count: changes.length } : changes[0];
}
