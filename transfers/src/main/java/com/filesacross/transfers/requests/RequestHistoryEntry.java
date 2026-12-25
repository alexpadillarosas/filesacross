package com.filesacross.transfers.requests;

import com.filesacross.core.history.HistoryEntry;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What happened to a Request. Whatever this release doesn't know, because a later one wrote it, is
 * null or left out.
 *
 * @param actorName or null when nobody of the practice did it, or somebody without a name
 * @param from the status before, or null
 * @param to the status afterwards, or null
 * @param reason why it was closed, or null
 */
public record RequestHistoryEntry(
    UUID id,
    RequestEvent event,
    Instant at,
    HistoryActor actor,
    String actorName,
    Status from,
    Status to,
    ClosedReason reason,
    List<PackPart> changed) {

  static RequestHistoryEntry of(HistoryEntry entry) {
    return new RequestHistoryEntry(
        entry.id(),
        Known.of(RequestEvent.class, entry.type()),
        entry.at(),
        HistoryActor.of(entry),
        entry.actorName(),
        Known.of(Status.class, entry.oldStatus()),
        Known.of(Status.class, entry.newStatus()),
        Known.of(ClosedReason.class, entry.reason()),
        entry.changed().stream()
            .map(part -> Known.of(PackPart.class, part))
            .filter(Objects::nonNull)
            .toList());
  }
}
