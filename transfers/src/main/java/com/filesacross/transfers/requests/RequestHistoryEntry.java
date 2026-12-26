package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.EndReason;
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
 * @param problem what the Patient said is wrong with the form, or null
 * @param ended why the form was closed unsigned, or null
 * @param method how the form was signed, or null
 * @param wrongDates how many wrong dates of birth were given before that, or null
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
    FormProblem problem,
    EndReason ended,
    SigningMethod method,
    Integer wrongDates,
    List<PackPart> changed) {

  static RequestHistoryEntry of(HistoryEntry entry) {
    var event = Known.of(RequestEvent.class, entry.type());
    var reason = entry.reason();
    // What a reason means depends on the event, because the same word can be in each of the lists.
    return new RequestHistoryEntry(
        entry.id(),
        event,
        entry.at(),
        HistoryActor.of(entry),
        entry.actorName(),
        Known.of(Status.class, entry.oldStatus()),
        Known.of(Status.class, entry.newStatus()),
        event == RequestEvent.REQUEST_STATUS_CHANGED ? Known.of(ClosedReason.class, reason) : null,
        event == RequestEvent.SIGNING_RETURNED ? Known.of(FormProblem.class, reason) : null,
        event == RequestEvent.SIGNING_ENDED ? Known.of(EndReason.class, reason) : null,
        event == RequestEvent.SIGNING_FINISHED
            ? Known.of(SigningMethod.class, entry.method())
            : null,
        event == RequestEvent.SIGNING_ENDED ? entry.wrongTries() : null,
        entry.changed().stream()
            .map(part -> Known.of(PackPart.class, part))
            .filter(Objects::nonNull)
            .toList());
  }
}
